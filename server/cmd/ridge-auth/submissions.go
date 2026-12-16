package main

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"io"
	"math"
	"mime"
	"net/http"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"
)

const submissionPath = "/v1/community/route-submissions"

type routeRequest struct {
	Before     int64   `json:"before,omitempty"`
	Action     string  `json:"action"`
	ID         string  `json:"id,omitempty"`
	ClientID   string  `json:"clientId,omitempty"`
	Name       string  `json:"name,omitempty"`
	City       string  `json:"city,omitempty"`
	Category   string  `json:"category,omitempty"`
	Difficulty int     `json:"difficulty,omitempty"`
	Confirmed  bool    `json:"confirmed,omitempty"`
	Points     [][]int `json:"points,omitempty"`
}

func (r routeRequest) meters() int {
	if !clientID.MatchString(r.ClientID) || !r.Confirmed || r.ID != "" || len(r.Points) < 2 || len(r.Points) > 5000 || r.Difficulty < 1 || r.Difficulty > 5 {
		return 0
	}
	switch r.Category {
	case "road", "greenway", "mountain", "tour":
	default:
		return 0
	}
	for _, s := range []string{r.Name, r.City} {
		if strings.TrimSpace(s) == "" || utf8.RuneCountInString(s) > 60 || strings.IndexFunc(s, unicode.IsControl) >= 0 {
			return 0
		}
	}
	total := 0.0
	for i, p := range r.Points {
		if len(p) != 2 || p[0] < -85051128 || p[0] > 85051128 || p[1] < -180000000 || p[1] > 180000000 {
			return 0
		}
		if i > 0 {
			last := r.Points[i-1]
			step := math.Hypot(float64(p[0]-last[0]), float64(p[1]-last[1])*math.Cos(float64(p[0]+last[0])*math.Pi/360000000)) * .111195
			if step > 1000 {
				return 0
			}
			total += step
		}
	}
	if total < 10 || total > 300000 {
		return 0
	}
	return int(math.Round(total))
}

func (a *authAPI) submissions(w http.ResponseWriter, r *http.Request) {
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
	if t, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type")); t != "application/json" {
		problem(w, 415, "json_required")
		return
	}
	if r.ContentLength > 256<<10 {
		problem(w, 413, "too_large")
		return
	}
	var in routeRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10))
	dec.DisallowUnknownFields()
	if dec.Decode(&in) != nil || dec.Decode(new(any)) != io.EOF {
		problem(w, 400, "invalid_request")
		return
	}
	if in.Before < 0 || (in.Action != "list" && in.Before != 0) {
		problem(w, 400, "invalid_cursor")
		return
	}
	if in.Action == "submit" && !a.canWrite(w, r, "publishing") {
		return
	}
	if in.Action != "submit" && (in.Name != "" || in.City != "" || in.ClientID != "" || in.Category != "" || in.Difficulty != 0 || in.Points != nil) {
		problem(w, 400, "unexpected_data")
		return
	}
	tx, err := a.store.db.Begin(ctx)
	if err != nil {
		fail(w, err)
		return
	}
	defer tx.Rollback(ctx)
	if _, err = tx.Exec(ctx, "SELECT set_config('ridge.route_owner',$1,true)", user.ID); err != nil {
		fail(w, err)
		return
	}
	var result any
	var id string
	switch in.Action {
	case "submit":
		m := in.meters()
		if m == 0 {
			problem(w, 422, "invalid_route")
			return
		}
		raw, _ := json.Marshal(in)
		sum := sha256.Sum256(raw)
		if _, err = tx.Exec(ctx, "SELECT pg_advisory_xact_lock(hashtextextended($1,98))", user.ID); err != nil {
			fail(w, err)
			return
		}
		var same bool
		err = tx.QueryRow(ctx, `SELECT id::text,fingerprint=$3 FROM route_review.items WHERE owner=$1 AND client_id=$2`, user.ID, in.ClientID, sum[:]).Scan(&id, &same)
		if err == nil && !same {
			problem(w, 409, "retry_conflict")
			return
		}
		if errors.Is(err, pgx.ErrNoRows) {
			pts, _ := json.Marshal(in.Points)
			err = tx.QueryRow(ctx, `INSERT INTO route_review.items(owner,client_id,fingerprint,name,city,category,difficulty,meters,points)
    SELECT $1::uuid,$2,$3,$4,$5,$6,$7,$8,$9::jsonb WHERE (SELECT count(*) FROM route_review.items WHERE owner=$1 AND stage='pending')<10 RETURNING id::text`,
				user.ID, in.ClientID, sum[:], in.Name, in.City, in.Category, in.Difficulty, m, pts).Scan(&id)
			if errors.Is(err, pgx.ErrNoRows) {
				problem(w, 429, "pending_limit")
				return
			}
		}
		result = map[string]string{"id": id}
	case "list":
		if in.Confirmed || in.ID != "" {
			problem(w, 400, "invalid_request")
			return
		}
		var data json.RawMessage
		err = tx.QueryRow(ctx, `SELECT json_build_object('items',coalesce(json_agg(v),'[]')) FROM
      (SELECT id::text,name,stage,reason FROM route_review.items WHERE owner=$1 AND ($2::bigint=0 OR id<$2) ORDER BY id::bigint DESC LIMIT 50) v`, user.ID, in.Before).Scan(&data)
		result = data
	case "withdraw":
		if !in.Confirmed || in.ID == "" {
			problem(w, 400, "confirm")
			return
		}
		err = tx.QueryRow(ctx, `UPDATE route_review.items SET stage='withdrawn' WHERE owner=$1 AND id::text=$2 AND stage IN ('pending','published','withdrawn') RETURNING id::text`, user.ID, in.ID).Scan(&id)
		result = map[string]string{"id": id}
	default:
		problem(w, 400, "invalid_request")
		return
	}
	if errors.Is(err, pgx.ErrNoRows) {
		problem(w, 404, "missing")
		return
	}
	if err == nil {
		err = tx.Commit(ctx)
	}
	if err != nil {
		fail(w, err)
		return
	}
	reply(w, 200, result)
}
