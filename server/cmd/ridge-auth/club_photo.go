package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"image"
	"image/jpeg"
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
)

const (
	photoPath = "/v1/community/photo"
	photoBody = 2 << 20
	photoSize = 1 << 20
	photoSide = 1440
)

var (
	photoSlots  = make(chan struct{}, 3)
	encodeSlot  = make(chan struct{}, 1)
	photoQuota  = errors.New("photo quota")
	badPhoto    = errors.New("invalid photo")
	photoBudget = photoLimiter{}
)

type photoLimiter struct {
	sync.Mutex
	until  time.Time
	counts map[string]int
}

// Supplement the router's per-IP limit with a bounded per-account budget
// before decoding pixels. Invalid attempts count as uploads as well.
func (l *photoLimiter) allow(uid string, now time.Time) bool {
	l.Lock()
	defer l.Unlock()
	if !now.Before(l.until) {
		l.counts = make(map[string]int)
		l.until = now.Add(time.Minute)
	}
	n := l.counts[uid]
	if n >= 6 || (n == 0 && len(l.counts) >= 4096) {
		return false
	}
	l.counts[uid] = n + 1
	return true
}

type photoRequest struct {
	Action    string   `json:"action"`
	ID        int64    `json:"id,omitempty"`
	Thumb     bool     `json:"thumb,omitempty"`
	Client    string   `json:"clientId,omitempty"`
	Text      string   `json:"text,omitempty"`
	JPEG      []byte   `json:"jpeg,omitempty"`
	Confirmed bool     `json:"confirmed,omitempty"`
	Topic     string   `json:"topic,omitempty"`
	Area      string   `json:"area,omitempty"`
	Extra     [][]byte `json:"extra,omitempty"`
	Position  int      `json:"position,omitempty"`
}
type clubPhoto struct {
	digest        [32]byte
	jpeg, preview []byte
}

func makeClubPhoto(src []byte) (*clubPhoto, error) {
	if len(src) < 4 || len(src) > photoSize || src[0] != 0xff || src[1] != 0xd8 ||
		src[len(src)-2] != 0xff || src[len(src)-1] != 0xd9 {
		return nil, badPhoto
	}
	cfg, err := jpeg.DecodeConfig(bytes.NewReader(src))
	if err != nil || cfg.Width < 1 || cfg.Height < 1 || cfg.Width > photoSide || cfg.Height > photoSide {
		return nil, badPhoto
	}
	pic, err := jpeg.Decode(bytes.NewReader(src))
	if err != nil || pic.Bounds().Dx() != cfg.Width || pic.Bounds().Dy() != cfg.Height {
		return nil, badPhoto
	}
	// The encoder writes pixels only. Never return the supplied JPEG,
	// including for an already-small image.
	var clean bytes.Buffer
	if jpeg.Encode(&clean, pic, &jpeg.Options{Quality: 84}) != nil || clean.Len() > photoSize {
		return nil, badPhoto
	}
	out := &clubPhoto{digest: sha256.Sum256(src), jpeg: clean.Bytes()}
	side := max(cfg.Width, cfg.Height)
	if side <= 600 && clean.Len() <= 256<<10 {
		out.preview = out.jpeg
		return out, nil
	}
	w, h := max(1, cfg.Width*600/side), max(1, cfg.Height*600/side)
	thumb := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			thumb.Set(x, y, pic.At((2*x+1)*cfg.Width/(2*w), (2*y+1)*cfg.Height/(2*h)))
		}
	}
	var small bytes.Buffer
	if jpeg.Encode(&small, thumb, &jpeg.Options{Quality: 74}) != nil || small.Len() > 256<<10 {
		return nil, badPhoto
	}
	out.preview = small.Bytes()
	return out, nil
}

func insertClubPhotos(ctx context.Context, tx pgx.Tx, uid string, id int64, photos []*clubPhoto) error {
	// Limit live stored images across all riders as well as per rider. Quota
	// and both inserts commit together. Never retain a post with a missing photo.
	if _, err := tx.Exec(ctx, "SELECT pg_advisory_xact_lock(7107,1)"); err != nil {
		return err
	}
	var own, total int
	if err := tx.QueryRow(ctx, `SELECT count(*) FILTER (WHERE m.owner=$1),count(*)
        FROM club.photos p JOIN club.messages m ON p.message=m.id`, uid).Scan(&own, &total); err != nil {
		return err
	}
	if own+len(photos) > 64 || total+len(photos) > 1024 {
		return photoQuota
	}
	for index, p := range photos {
		if _, err := tx.Exec(ctx, `INSERT INTO club.photos(message,digest,jpeg,preview,position) VALUES($1,$2,$3,$4,$5)`, id, p.digest[:], p.jpeg, p.preview, index); err != nil {
			return err
		}
	}
	return nil
}

func (a *authAPI) photo(w http.ResponseWriter, r *http.Request) {
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !ok || len(r.Header.Values("Authorization")) != 1 || !validOpaque(token) {
		fail(w, denied)
		return
	}
	ctx := r.Context()
	user, err := a.store.current(ctx, token)
	if err != nil {
		fail(w, err)
		return
	}
	typ, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || typ != "application/json" {
		problem(w, 415, "json_required")
		return
	}
	if r.ContentLength > photoBody {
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
	var in photoRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, photoBody))
	dec.DisallowUnknownFields()
	err = dec.Decode(&in)
	if err == nil {
		err = dec.Decode(new(any))
		if err == nil {
			err = badPhoto
		} else if err == io.EOF {
			err = nil
		}
	}
	if err != nil {
		var tooBig *http.MaxBytesError
		if errors.As(err, &tooBig) {
			problem(w, 413, "too_large")
		} else {
			problem(w, 400, "invalid_request")
		}
		return
	}
	switch in.Action {
	case "get":
		if in.ID <= 0 || in.Client != "" || in.Text != "" || in.JPEG != nil || in.Confirmed || in.Area != "" || in.Topic != "" || in.Extra != nil || in.Position < 0 || in.Position > 8 {
			problem(w, 400, "invalid_request")
			return
		}
		var data []byte
		err = a.store.db.QueryRow(ctx, `SELECT CASE WHEN $3::boolean THEN p.preview ELSE p.jpeg END
            FROM club.photos p JOIN club.messages m ON m.id=p.message
            WHERE m.id=$1 AND m.parent IS NULL AND p.position=$4 AND club.connected(m.owner,$2)
            AND NOT EXISTS(SELECT FROM club.reports r WHERE r.message=m.id AND r.rider=$2)`,
			in.ID, user.ID, in.Thumb, in.Position).Scan(&data)
		if errors.Is(err, pgx.ErrNoRows) {
			problem(w, 404, "missing")
			return
		}
		if err != nil {
			fail(w, err)
			return
		}
		w.Header().Set("Content-Type", "image/jpeg")
		w.Header().Set("Content-Length", strconv.Itoa(len(data)))
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(data)
	case "publish":
		if !a.canWrite(w, r, "publishing") {
			return
		}
		post := clubRequest{Action: "publish", Client: in.Client, Text: strings.TrimSpace(in.Text), Topic: in.Topic, Area: in.Area}
		if in.ID != 0 || !in.Confirmed || in.Thumb || !post.valid() || len(in.JPEG) == 0 || in.Position != 0 || len(in.Extra) > 8 {
			problem(w, 400, "invalid_request")
			return
		}
		if !photoBudget.allow(user.ID, time.Now()) {
			fail(w, throttled)
			return
		}
		select {
		case encodeSlot <- struct{}{}:
			defer func() { <-encodeSlot }()
		default:
			fail(w, throttled)
			return
		}
		photos := make([]*clubPhoto, 0, len(in.Extra)+1)
		for _, src := range append([][]byte{in.JPEG}, in.Extra...) {
			photo, err := makeClubPhoto(src)
			if err != nil {
				problem(w, 400, "invalid_photo")
				return
			}
			photos = append(photos, photo)
		}
		result, err := a.store.clubPost(ctx, user.ID, post, photos)
		switch {
		case errors.Is(err, photoQuota):
			problem(w, 409, "photo_limit")
		case errors.Is(err, missingMessage):
			problem(w, 404, "missing")
		case err != nil:
			fail(w, err)
		default:
			reply(w, 200, result)
		}
	default:
		problem(w, 400, "invalid_request")
	}
}
