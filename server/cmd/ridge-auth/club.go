package main

import (
	"bytes"
	"context"
	"encoding/hex"
	"errors"
	"net/http"
	"regexp"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
)

const clubPath = "/v1/community/club"

var clientID = regexp.MustCompile("^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$")
var missingMessage = errors.New("message unavailable")

type clubRequest struct {
	Action string `json:"action"`
	ID     int64  `json:"id"`
	Before int64  `json:"before"`
	Client string `json:"clientId"`
	Text   string `json:"text"`
	Topic  string `json:"topic,omitempty"`
	Area   string `json:"area,omitempty"`
}
type message struct {
	ID      int64     `json:"id"`
	Name    string    `json:"name"`
	Text    string    `json:"text"`
	At      time.Time `json:"at"`
	Mine    bool      `json:"mine"`
	Liked   bool      `json:"liked"`
	Likes   int       `json:"likes"`
	Replies int       `json:"replies"`
	Photo   bool      `json:"photo,omitempty"`
	Photos  int       `json:"photos,omitempty"`
	Topic   string    `json:"topic,omitempty"`
	Area    string    `json:"area,omitempty"`
	Avatar  []byte    `json:"avatar,omitempty"`
}

var clubArea = regexp.MustCompile(`^-?([0-8]?[0-9][.][0-9]|90[.]0),-?([0-9]?[0-9][.][0-9]|1[0-7][0-9][.][0-9]|180[.]0)$`)

func (m clubRequest) valid() bool {
	switch m.Topic {
	case "", "求助", "路况", "约骑", "装备", "骑行", "技巧", "赛事", "日常":
	default:
		return false
	}
	if m.Topic != "" && (m.ID != 0 || (m.Action != "publish" && m.Action != "list")) {
		return false
	}
	if m.Area != "" && (m.ID != 0 || m.Action != "publish" || !clubArea.MatchString(m.Area)) {
		return false
	}
	if m.ID < 0 || m.Before < 0 {
		return false
	}
	if m.Action == "publish" {
		limit := 600
		if m.ID == 0 {
			limit = 2000
		}
		return m.Before == 0 && clientID.MatchString(m.Client) && strings.TrimSpace(m.Text) != "" && utf8.RuneCountInString(m.Text) <= limit &&
			!strings.ContainsFunc(m.Text, func(r rune) bool {
				return r == '\uFFFD' || unicode.IsControl(r) && r != '\n' || r >= '\u202a' && r <= '\u202e'
			})
	}
	if m.Client != "" || m.Text != "" {
		return false
	}
	switch m.Action {
	case "list":
		return true
	case "inbox":
		return m.ID == 0
	case "like", "unlike", "remove", "report":
		return m.ID > 0 && m.Before == 0
	}
	return false
}
func (a *authAPI) club(w http.ResponseWriter, r *http.Request) {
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
	var input clubRequest
	if !readJSON(w, r, &input) {
		return
	}
	input.Text = strings.TrimSpace(input.Text)
	if !input.valid() {
		problem(w, 400, "invalid_request")
		return
	}
	var result any
	switch input.Action {
	case "list":
		result, err = a.store.clubList(ctx, user.ID, input)
	case "inbox":
		result, err = a.store.clubInbox(ctx, user.ID, input.Before)
	case "publish":
		if !a.canWrite(w, r, "publishing") {
			return
		}
		result, err = a.store.clubPost(ctx, user.ID, input, nil)
	default:
		var cmd pgconn.CommandTag
		switch input.Action {
		case "remove":
			cmd, err = a.store.db.Exec(ctx, "DELETE FROM club.messages WHERE id=$1 AND owner=$2", input.ID, user.ID)
			if err == nil && cmd.RowsAffected() != 1 {
				err = missingMessage
			}
		case "like":
			_, err = a.store.db.Exec(ctx, `INSERT INTO club.hearts(message,rider)
                SELECT m.id,$2 FROM club.messages m WHERE m.id=$1 AND club.connected(m.owner,$2)
                AND NOT EXISTS(SELECT FROM club.reports r WHERE r.rider=$2 AND r.message IN(m.id,m.parent))
                AND NOT EXISTS(SELECT FROM club.messages root WHERE root.id=m.parent AND NOT club.connected(root.owner,$2))
                ON CONFLICT DO NOTHING`, input.ID, user.ID)
		case "unlike":
			_, err = a.store.db.Exec(ctx, "DELETE FROM club.hearts WHERE message=$1 AND rider=$2", input.ID, user.ID)
		case "report":
			_, err = a.store.db.Exec(ctx, `INSERT INTO club.reports(message,rider)
                SELECT m.id,$2 FROM club.messages m WHERE m.id=$1 AND m.owner<>$2 AND club.connected(m.owner,$2)
                AND NOT EXISTS(SELECT FROM club.messages root WHERE root.id=m.parent AND NOT club.connected(root.owner,$2))
                ON CONFLICT DO NOTHING`, input.ID, user.ID)
		}
		result = map[string]bool{"ok": true}
	}
	var pe *pgconn.PgError
	if errors.Is(err, missingMessage) || errors.As(err, &pe) && pe.Code == "23503" {
		problem(w, 404, "missing")
		return
	}
	if err != nil {
		fail(w, err)
		return
	}
	reply(w, 200, result)
}

const clubMessageSelect = `SELECT m.id,m.owner::text,m.body,m.created_at,
 EXISTS(SELECT FROM club.hearts WHERE message=m.id AND rider=$1),
 (SELECT count(*) FROM club.hearts WHERE message=m.id AND club.connected(rider,$1)),
 (SELECT count(*) FROM club.messages c WHERE c.parent=m.id AND club.connected(c.owner,$1) AND NOT EXISTS (
 SELECT FROM club.reports r WHERE r.message=c.id AND r.rider=$1))
  ,(SELECT count(*) FROM club.photos p WHERE p.message=m.id),m.topic,m.area,
 coalesce((SELECT p.nickname FROM club.profiles p WHERE p.owner=m.owner),''),
 (SELECT p.thumb FROM club.profiles p WHERE p.owner=m.owner) FROM club.messages m`

func (s store) clubName(owner string) string {
	return "骑友 " + strings.ToUpper(hex.EncodeToString(s.key("club-name/v1/" + owner)[:4]))
}

func (s store) scanClubMessage(row pgx.Row, uid string) (message, error) {
	var m message
	var owner string
	if err := row.Scan(&m.ID, &owner, &m.Text, &m.At, &m.Liked, &m.Likes, &m.Replies, &m.Photos, &m.Topic, &m.Area, &m.Name, &m.Avatar); err != nil {
		return message{}, err
	}
	if m.Name == "" {
		m.Name = s.clubName(owner)
	}
	m.Photo = m.Photos > 0
	m.Mine = owner == uid
	return m, nil
}

func (s store) clubList(ctx context.Context, uid string, in clubRequest) (any, error) {
	items := make([]message, 0, 15)
	var parent *message
	// A notification can link into an older thread beyond the first feed page.
	// A removed or hidden thread is indistinguishable from an unknown one.
	if in.ID > 0 {
		root, err := s.scanClubMessage(s.db.QueryRow(ctx, clubMessageSelect+`
          WHERE m.id=$2 AND m.parent IS NULL AND club.connected(m.owner,$1)
          AND NOT EXISTS(SELECT FROM club.reports r WHERE r.message=m.id AND r.rider=$1)`, uid, in.ID), uid)
		if errors.Is(err, pgx.ErrNoRows) {
			return map[string]any{"items": items, "before": 0, "parent": nil}, nil
		}
		if err != nil {
			return nil, err
		}
		parent = &root
	}
	rows, err := s.db.Query(ctx, clubMessageSelect+` WHERE
 (($2::bigint=0 AND m.parent IS NULL) OR (m.parent=$2 AND NOT EXISTS(
 SELECT FROM club.reports r WHERE r.message=$2 AND r.rider=$1)))
 AND club.connected(m.owner,$1)
 AND NOT EXISTS(SELECT FROM club.messages root WHERE root.id=m.parent AND NOT club.connected(root.owner,$1))
 AND ($3::bigint=0 OR m.id<$3) AND ($4::text='' OR m.topic=$4)
 AND NOT EXISTS(SELECT FROM club.reports r WHERE r.message=m.id AND r.rider=$1)
 ORDER BY m.id DESC LIMIT 16`, uid, in.ID, in.Before, in.Topic)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var next int64
	for rows.Next() {
		if len(items) == 15 {
			next = items[len(items)-1].ID
			break
		}
		m, err := s.scanClubMessage(rows, uid)
		if err != nil {
			return nil, err
		}
		items = append(items, m)
	}
	return map[string]any{"items": items, "before": next, "parent": parent}, rows.Err()
}

func (s store) clubPost(ctx context.Context, uid string, in clubRequest, photos []*clubPhoto) (any, error) {
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback(ctx)
	// Serialize retries by this rider, including from a second phone.
	if _, err = tx.Exec(ctx, "SELECT pg_advisory_xact_lock(hashtextextended($1,0))", uid); err != nil {
		return nil, err
	}
	var id, parent int64
	var body, area, topic string
	var digests [][]byte
	err = tx.QueryRow(ctx, `SELECT m.id,coalesce(m.parent,0),m.body,m.topic,m.area,
        ARRAY(SELECT p.digest FROM club.photos p WHERE p.message=m.id ORDER BY p.position)
        FROM club.messages m WHERE m.owner=$1 AND m.client_id=$2`, uid, in.Client).Scan(&id, &parent, &body, &topic, &area, &digests)
	if err == nil {
		if parent != in.ID || in.Text != body || in.Topic != topic || in.Area != area || len(digests) != len(photos) {
			return nil, missingMessage
		}
		for i, digest := range digests {
			if !bytes.Equal(digest, photos[i].digest[:]) {
				return nil, missingMessage
			}
		}
		return map[string]int64{"id": id}, nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return nil, err
	}
	var count int
	if err = tx.QueryRow(ctx, "SELECT count(*) FROM club.messages WHERE owner=$1 AND created_at>now()-interval '1 minute'", uid).Scan(&count); err != nil {
		return nil, err
	}
	if count >= 8 {
		return nil, throttled
	}
	err = tx.QueryRow(ctx, `INSERT INTO club.messages(owner,client_id,parent,body,topic,area)
 SELECT $1,$2,nullif($3::bigint,0),$4,$5,$6 WHERE $3=0 OR EXISTS(
 SELECT FROM club.messages m WHERE id=$3 AND parent IS NULL AND club.connected(m.owner,$1)
 AND NOT EXISTS(SELECT FROM club.reports WHERE message=$3 AND rider=$1))
 RETURNING id`, uid, in.Client, in.ID, in.Text, in.Topic, in.Area).Scan(&id)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, missingMessage
	}
	if err != nil {
		return nil, err
	}
	if len(photos) > 0 {
		if err = insertClubPhotos(ctx, tx, uid, id, photos); err != nil {
			return nil, err
		}
	}
	return map[string]int64{"id": id}, tx.Commit(ctx)
}
