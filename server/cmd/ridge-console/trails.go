package main

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"
)

// The list projection deliberately excludes the geometry, which can be up to
// 5000 points per route. Compute permissions and open expiry on the DB clock.
const parkProjection = `id::text AS id,revision,name,city,difficulty,distance_m AS "distanceM",ascent_m AS "ascentM",
 description,park,permission,to_char(expires,'YYYY-MM-DD') AS expires,
 CASE WHEN status='open' AND checked_at<=now()-interval '168 hours' THEN 'unknown' ELSE status END AS status,
 CASE WHEN status='open' AND checked_at<=now()-interval '168 hours' THEN '' ELSE advisory END AS advisory,
 checked_at AS "checkedAt",jsonb_array_length(points) AS samples, updated_at AS "updatedAt",
 CASE WHEN withdrawn_at IS NOT NULL THEN 'withdrawn' WHEN published_at IS NOT NULL THEN 'published' ELSE 'draft' END AS stage`
const parkByID = `SELECT row_to_json(t) FROM (SELECT ` + parkProjection + `,points FROM ops.park_trails WHERE id=$1) t`

func (a *server) parks(w http.ResponseWriter, r *http.Request) {
	offset, _ := strconv.Atoi(r.URL.Query().Get("offset"))
	var data json.RawMessage
	err := a.db.QueryRow(r.Context(), `SELECT json_build_object(
 'total',(SELECT count(*) FROM ops.park_trails),
 'items',coalesce(json_agg(rows ORDER BY rows."updatedAt" DESC,rows.id::bigint DESC),'[]'::json))
 FROM (SELECT `+parkProjection+` FROM ops.park_trails p ORDER BY p.updated_at DESC,p.id DESC LIMIT 30 OFFSET $1) rows`, offset).Scan(&data)
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, data)
}
func parseID(s string) (int64, bool) {
	id, err := strconv.ParseInt(s, 10, 64)
	return id, err == nil && id > 0 && strconv.FormatInt(id, 10) == s
}
func (a *server) parkDetail(w http.ResponseWriter, r *http.Request) {
	id, ok := parseID(strings.TrimPrefix(r.URL.Path, "/admin/trails/"))
	if !ok {
		fail(w, 404, "missing")
		return
	}
	var data json.RawMessage
	err := a.db.QueryRow(r.Context(), parkByID, id).Scan(&data)
	if errors.Is(err, pgx.ErrNoRows) {
		fail(w, 404, "missing")
		return
	}
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, data)
}

type parkChange struct {
	Action      string `json:"action"`
	ID          string `json:"id"`
	Revision    int    `json:"revision"`
	Park        string `json:"park"`
	Name        string `json:"name"`
	City        string `json:"city"`
	Difficulty  int    `json:"difficulty"`
	Ascent      int    `json:"ascentM"`
	Description string `json:"description"`
	Permission  string `json:"permission"`
	Expires     string `json:"expires"`
	Status      string `json:"status"`
	Advisory    string `json:"advisory"`
	GPX         string `json:"gpx"`
	Confirmed   bool   `json:"confirmed"`
}

func parkText(s *string, size int, required, multiline bool) bool {
	*s = strings.TrimSpace(*s)
	return (!required || *s != "") && utf8.RuneCountInString(*s) <= size && !strings.ContainsFunc(*s, func(c rune) bool {
		return c == utf8.RuneError || unicode.IsControl(c) && !(multiline && c == '\n') || c >= 0x202a && c <= 0x202e || c >= 0x2066 && c <= 0x2069
	})
}
func parsePark(raw json.RawMessage) (p parkChange, ok bool) {
	var fields map[string]json.RawMessage
	if json.Unmarshal(raw, &p) != nil || json.Unmarshal(raw, &fields) != nil {
		return
	}
	keys := "id action revision"
	if p.ID == "0" {
		if p.Action != "save" || p.Revision != 0 {
			return
		}
	} else if _, valid := parseID(p.ID); !valid || p.Revision < 1 || p.Revision > 2147483647 {
		return
	}
	switch p.Action {
	case "save":
		keys += " name city park permission expires difficulty ascentM description status advisory"
		if fields["gpx"] != nil {
			keys += " gpx"
			if p.GPX == "" {
				return
			}
		}
		if !parkText(&p.Name, 100, true, false) || !parkText(&p.Park, 60, true, false) || !parkText(&p.City, 60, true, false) ||
			!parkText(&p.Description, 2000, false, true) || !parkText(&p.Permission, 200, true, true) ||
			p.Difficulty < 1 || p.Difficulty > 5 || p.Ascent < 0 || p.Ascent > 50000 {
			return
		}
		if d, e := time.Parse(time.DateOnly, p.Expires); e != nil || d.Year() < 1 {
			return
		}
	case "condition":
		keys += " confirmed status advisory"
		if !p.Confirmed {
			return
		}
	case "withdraw", "publish":
		keys += " confirmed"
		if !p.Confirmed {
			return
		}
	default:
		return
	}
	if p.Action == "condition" || p.Action == "save" {
		if (p.Status != "unknown" && p.Status != "open" && p.Status != "closed") || !parkText(&p.Advisory, 240, p.Status == "closed", true) {
			return
		}
	}
	for _, key := range strings.Fields(keys) {
		if fields[key] == nil || string(fields[key]) == "null" {
			return
		}
		delete(fields, key)
	}
	return p, len(fields) == 0
}

func (a *server) changePark(w http.ResponseWriter, r *http.Request) {
	var raw json.RawMessage
	if !read(w, r, &raw) {
		return
	}
	change, ok := parsePark(raw)
	if !ok {
		fail(w, 422, "invalid_trail")
		return
	}
	var shape parkGeometry
	if change.ID == "0" || change.GPX != "" {
		if shape, ok = geometry(change.GPX); !ok {
			fail(w, 422, "invalid_gpx")
			return
		}
	}
	ctx := r.Context()
	tx, err := a.db.Begin(ctx)
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	defer tx.Rollback(ctx)
	id, _ := parseID(change.ID)
	if id != 0 {
		var revision int
		var published, expired bool
		err = tx.QueryRow(ctx, `SELECT revision,published_at IS NOT NULL AND withdrawn_at IS NULL,
     expires<(now() AT TIME ZONE 'Asia/Shanghai')::date FROM ops.park_trails WHERE id=$1 FOR UPDATE`, id).Scan(&revision, &published, &expired)
		if errors.Is(err, pgx.ErrNoRows) {
			fail(w, 404, "missing")
			return
		}
		if err != nil {
			fail(w, 503, "unavailable")
			return
		}
		if revision != change.Revision || published != (change.Action == "condition" || change.Action == "withdraw") {
			fail(w, 409, "stale_trail")
			return
		}
		if expired && (change.Action == "publish" || change.Action == "condition") {
			fail(w, 422, "expired_permission")
			return
		}
	}
	switch change.Action {
	case "save":
		args := []any{change.Name, change.City, change.Park, change.Permission, change.Expires, change.Difficulty,
			change.Ascent, change.Description, change.Status, change.Advisory, shape.Metres, shape.Points}
		if id == 0 {
			err = tx.QueryRow(ctx, `INSERT INTO ops.park_trails(name,city,park,permission,expires,difficulty,ascent_m,
    description,status,advisory,distance_m,points,checked_at)
    VALUES($1,$2,$3,$4,$5::text::date,$6,$7,$8,$9,$10,$11,$12,now()) RETURNING id`, args...).Scan(&id)
		} else {
			_, err = tx.Exec(ctx, `UPDATE ops.park_trails SET name=$1,city=$2,park=$3,permission=$4,expires=$5::text::date,
    difficulty=$6,ascent_m=$7,description=$8,status=$9,advisory=$10,
    distance_m=coalesce(nullif($11::int,0),distance_m),points=coalesce($12::jsonb,points),
    checked_at=CASE WHEN status=$9 THEN checked_at ELSE now() END,published_at=NULL,withdrawn_at=NULL
    WHERE id=$13`, append(args, id)...)
		}
	case "publish":
		_, err = tx.Exec(ctx, `UPDATE ops.park_trails SET published_at=now(),withdrawn_at=NULL WHERE id=$1`, id)
	case "condition":
		_, err = tx.Exec(ctx, `UPDATE ops.park_trails SET status=$2,advisory=$3,checked_at=now() WHERE id=$1`, id, change.Status, change.Advisory)
	case "withdraw":
		_, err = tx.Exec(ctx, `UPDATE ops.park_trails SET withdrawn_at=now() WHERE id=$1`, id)
	}
	var result json.RawMessage
	if err == nil {
		err = tx.QueryRow(ctx, parkByID, id).Scan(&result)
	}
	if err != nil || tx.Commit(ctx) != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, result)
}
