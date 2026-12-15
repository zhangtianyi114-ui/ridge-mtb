package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"image"
	"image/jpeg"
	"io"
	"mime"
	"net/http"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"
)

const (
	profilePath = "/v1/community/profile"
	profileBody = 1 << 20
	avatarLimit = 128 << 10
	coverLimit  = 384 << 10
	thumbLimit  = 3 << 10
)

var profileBudget photoLimiter

// An author is addressed by a visible message, never a phone number or account ID.
// Owner-only actions always use the account from the authenticated session.
type profileRequest struct {
	Action       string `json:"action"`
	Message      int64  `json:"message,omitempty"`
	Before       int64  `json:"before,omitempty"`
	Revision     int64  `json:"revision,omitempty"`
	Nickname     string `json:"nickname,omitempty"`
	Bio          string `json:"bio,omitempty"`
	Avatar       []byte `json:"avatar,omitempty"`
	Cover        []byte `json:"cover,omitempty"`
	RemoveAvatar bool   `json:"removeAvatar,omitempty"`
	RemoveCover  bool   `json:"removeCover,omitempty"`
	Confirmed    bool   `json:"confirmed,omitempty"`
}

type riderSummary struct {
	ID    int64     `json:"id"`
	Text  string    `json:"text"`
	At    time.Time `json:"at"`
	Photo bool      `json:"photo"`
}

type riderProfile struct {
	Nickname string         `json:"nickname"`
	Bio      string         `json:"bio"`
	Avatar   []byte         `json:"avatar,omitempty"`
	Cover    []byte         `json:"cover,omitempty"`
	Mine     bool           `json:"mine"`
	Revision int64          `json:"revision,omitempty"`
	Posts    []riderSummary `json:"posts,omitempty"`
	Before   int64          `json:"before,omitempty"`
}

func profileText(s string, limit int) bool {
	return utf8.ValidString(s) && utf8.RuneCountInString(s) <= limit && !strings.ContainsFunc(s, func(r rune) bool {
		return unicode.IsControl(r) || r == '\uFFFD' || r == '\u061C' || r == '\u200B' || r == '\u200E' || r == '\u200F' ||
			r >= '\u2028' && r <= '\u202E' || r >= '\u2066' && r <= '\u2069' || r == '\uFEFF'
	})
}

func (in profileRequest) valid() bool {
	if in.Message < 0 || in.Before < 0 {
		return false
	}
	if in.Action == "save" {
		return in.Confirmed && in.Message == 0 && in.Before == 0 && in.Revision >= 0 &&
			in.Nickname != "" && strings.ContainsFunc(in.Nickname, func(r rune) bool { return unicode.IsGraphic(r) && !unicode.IsSpace(r) }) &&
			profileText(in.Nickname, 20) && profileText(in.Bio, 100) &&
			(in.Avatar == nil || (!in.RemoveAvatar && len(in.Avatar) > 0 && len(in.Avatar) <= avatarLimit)) &&
			(in.Cover == nil || (!in.RemoveCover && len(in.Cover) > 0 && len(in.Cover) <= coverLimit))
	}
	if in.Confirmed || in.Revision != 0 || in.Nickname != "" || in.Bio != "" || in.RemoveAvatar ||
		in.RemoveCover || in.Avatar != nil || in.Cover != nil {
		return false
	}
	return in.Action == "get" || ((in.Action == "summary" || in.Action == "edit") && in.Before == 0 && in.Message == 0)
}

func profileJPEG(pic image.Image, limit int) ([]byte, error) {
	var out bytes.Buffer
	for _, quality := range []int{86, 75, 60, 45, 30} {
		out.Reset()
		if jpeg.Encode(&out, pic, &jpeg.Options{Quality: quality}) != nil {
			return nil, badPhoto
		}
		if out.Len() <= limit {
			return out.Bytes(), nil
		}
	}
	return nil, badPhoto
}

// Android sends already cropped photos. Re-encode the pixels even if the file
// is small to discard EXIF, embedded thumbnails and arbitrary metadata.
func cleanProfileImage(src []byte, avatar bool) ([]byte, []byte, error) {
	if src == nil {
		return nil, nil, nil
	}
	limit, w, h := coverLimit, 1200, 600
	if avatar {
		limit, w, h = avatarLimit, 384, 384
	}
	if len(src) < 4 || len(src) > limit || src[len(src)-2] != 0xff || src[len(src)-1] != 0xd9 {
		return nil, nil, badPhoto
	}
	cfg, err := jpeg.DecodeConfig(bytes.NewReader(src))
	if err != nil || cfg.Width < 1 || cfg.Height < 1 || cfg.Width > w || cfg.Height > h ||
		cfg.Width*h != cfg.Height*w {
		return nil, nil, badPhoto
	}
	pic, err := jpeg.Decode(bytes.NewReader(src))
	if err != nil || pic.Bounds().Dx() != cfg.Width || pic.Bounds().Dy() != cfg.Height {
		return nil, nil, badPhoto
	}
	full, err := profileJPEG(pic, limit)
	if err != nil || !avatar {
		return full, nil, err
	}
	side := min(72, cfg.Width)
	small := image.NewRGBA(image.Rect(0, 0, side, side))
	for y := range side {
		for x := range side {
			small.Set(x, y, pic.At((2*x+1)*cfg.Width/(2*side), (2*y+1)*cfg.Height/(2*side)))
		}
	}
	thumb, err := profileJPEG(small, thumbLimit)
	return full, thumb, err
}

func (s store) saveProfile(ctx context.Context, uid string, in profileRequest) (int64, error) {
	if !profileBudget.allow(uid, time.Now()) {
		return 0, throttled
	}
	if in.Avatar != nil || in.Cover != nil {
		select {
		case encodeSlot <- struct{}{}:
			defer func() { <-encodeSlot }()
		default:
			return 0, throttled
		}
	}
	avatar, thumb, err := cleanProfileImage(in.Avatar, true)
	if err != nil {
		return 0, err
	}
	cover, _, err := cleanProfileImage(in.Cover, false)
	if err != nil {
		return 0, err
	}
	var rev int64
	if in.Revision == 0 {
		err = s.db.QueryRow(ctx, `INSERT INTO club.profiles(owner,nickname,bio,avatar,thumb,cover)
            VALUES($1,$2,$3,$4,$5,$6) ON CONFLICT(owner) DO NOTHING RETURNING revision`,
			uid, in.Nickname, in.Bio, avatar, thumb, cover).Scan(&rev)
	} else {
		err = s.db.QueryRow(ctx, `UPDATE club.profiles SET nickname=$2,bio=$3,
            avatar=CASE WHEN $7 THEN NULL ELSE coalesce($4,avatar) END,
            thumb=CASE WHEN $7 THEN NULL ELSE coalesce($5,thumb) END,
            cover=CASE WHEN $8 THEN NULL ELSE coalesce($6,cover) END,
            revision=revision+1 WHERE owner=$1 AND revision=$9 RETURNING revision`,
			uid, in.Nickname, in.Bio, avatar, thumb, cover, in.RemoveAvatar, in.RemoveCover, in.Revision).Scan(&rev)
	}
	return rev, err
}

func (s store) getProfile(ctx context.Context, uid string, in profileRequest) (riderProfile, error) {
	var out riderProfile
	tx, err := s.db.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly})
	if err != nil {
		return out, err
	}
	defer tx.Rollback(ctx)
	owner := uid
	if in.Message > 0 {
		err = tx.QueryRow(ctx, `SELECT m.owner::text FROM club.messages m WHERE m.id=$1 AND club.connected(m.owner,$2)
            AND NOT EXISTS(SELECT FROM club.messages root WHERE root.id=m.parent AND NOT club.connected(root.owner,$2))
            AND NOT EXISTS(SELECT FROM club.reports r WHERE r.rider=$2 AND (r.message=m.id OR r.message=m.parent))`,
			in.Message, uid).Scan(&owner)
		if err != nil {
			return out, err
		}
	}
	out.Mine = owner == uid
	err = tx.QueryRow(ctx, `SELECT nickname,bio,
        CASE WHEN $2 THEN thumb WHEN $3 THEN NULL ELSE avatar END,
        CASE WHEN $2 OR $3 THEN NULL ELSE cover END, revision FROM club.profiles WHERE owner=$1`,
		owner, in.Action == "summary", in.Before != 0).Scan(&out.Nickname, &out.Bio, &out.Avatar, &out.Cover, &out.Revision)
	if errors.Is(err, pgx.ErrNoRows) {
		out.Nickname = s.clubName(owner)
	} else if err != nil {
		return out, err
	}
	if !out.Mine {
		out.Revision = 0
	}
	if in.Action != "get" {
		return out, nil
	}
	rows, err := tx.Query(ctx, `SELECT m.id,left(m.body,120),m.created_at,EXISTS(SELECT FROM club.photos p WHERE p.message=m.id AND p.position=0)
        FROM club.messages m WHERE m.owner=$1 AND m.parent IS NULL AND ($2::bigint=0 OR m.id<$2)
        AND NOT EXISTS(SELECT FROM club.reports r WHERE r.message=m.id AND r.rider=$3)
        ORDER BY m.id DESC LIMIT 16`, owner, in.Before, uid)
	if err != nil {
		return out, err
	}
	defer rows.Close()
	for rows.Next() {
		if len(out.Posts) == 15 {
			out.Before = out.Posts[14].ID
			break
		}
		var p riderSummary
		if err := rows.Scan(&p.ID, &p.Text, &p.At, &p.Photo); err != nil {
			return out, err
		}
		out.Posts = append(out.Posts, p)
	}
	return out, rows.Err()
}

func (a *authAPI) profile(w http.ResponseWriter, r *http.Request) {
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !ok || len(r.Header.Values("Authorization")) != 1 || !validOpaque(token) {
		fail(w, denied)
		return
	}
	user, err := a.store.current(r.Context(), token)
	if err != nil {
		fail(w, err)
		return
	}
	typ, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || typ != "application/json" {
		problem(w, 415, "json_required")
		return
	}
	if r.ContentLength > profileBody {
		problem(w, 413, "too_large")
		return
	}
	select {
	case photoSlots <- struct{}{}:
		defer func() { <-photoSlots }()
	default:
		fail(w, throttled)
		return
	}
	var in profileRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, profileBody))
	dec.DisallowUnknownFields()
	if dec.Decode(&in) != nil || dec.Decode(new(any)) != io.EOF {
		problem(w, 400, "invalid_request")
		return
	}
	in.Nickname = strings.TrimSpace(in.Nickname)
	in.Bio = strings.TrimSpace(in.Bio)
	if !in.valid() {
		problem(w, 400, "invalid_request")
		return
	}
	if in.Action == "save" {
		rev, err := a.store.saveProfile(r.Context(), user.ID, in)
		switch {
		case errors.Is(err, pgx.ErrNoRows):
			problem(w, 409, "profile_changed")
		case errors.Is(err, badPhoto):
			problem(w, 400, "invalid_photo")
		case err != nil:
			fail(w, err)
		default:
			reply(w, 200, map[string]int64{"revision": rev})
		}
		return
	}
	p, err := a.store.getProfile(r.Context(), user.ID, in)
	switch {
	case errors.Is(err, pgx.ErrNoRows):
		problem(w, 404, "missing")
	case err != nil:
		fail(w, err)
	default:
		reply(w, 200, p)
	}
}
