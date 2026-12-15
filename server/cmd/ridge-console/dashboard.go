package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"

	"ridge/internal/rollout"
)

func (a *server) overview(w http.ResponseWriter, r *http.Request) {
	var raw []byte
	err := a.db.QueryRow(r.Context(), `SELECT json_build_object('today',today,'since',since,'registered',registered,'newToday',new_today,
 'dau',dau,'wau',wau,'mau',mau,'installsToday',installs_today,'installs30',installs_30,'posts',posts,'comments',comments,
 'teams',(SELECT count(*) FROM teams.directory WHERE closed_at IS NULL),'backups',backups,'pending',pending,
 'days',(SELECT json_agg(d ORDER BY date) FROM ops.daily d),
 'versions',coalesce((SELECT json_agg(v ORDER BY installs DESC,channel,code DESC) FROM ops.versions v),'[]'::json))
 FROM ops.summary`).Scan(&raw)
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, json.RawMessage(raw))
}
func (a *server) configs(w http.ResponseWriter, r *http.Request) {
	rows, err := a.db.Query(r.Context(), `SELECT `+rollout.Fields+` FROM
 (SELECT *,row_number() OVER(PARTITION BY channel ORDER BY revision DESC) AS n FROM ops.releases) t
 WHERE n<=21 ORDER BY revision DESC`)
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	defer rows.Close()
	current, history := []rollout.Config{}, []rollout.Config{}
	seen := map[string]bool{}
	for rows.Next() {
		c, e := rollout.Read(rows)
		if e != nil || !c.Valid() {
			fail(w, 503, "unavailable")
			return
		}
		if !seen[c.Channel] {
			current = append(current, c)
			seen[c.Channel] = true
		} else {
			history = append(history, c)
		}
	}
	if rows.Err() != nil || len(current) != 3 {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, map[string]any{"current": current, "history": history})
}

var stale = errors.New("stale revision")

func (a *server) appendConfig(ctx context.Context, c rollout.Config) (rollout.Config, error) {
	tx, err := a.db.Begin(ctx)
	if err != nil {
		return c, err
	}
	defer tx.Rollback(ctx)
	if _, err = tx.Exec(ctx, "SELECT pg_advisory_xact_lock(8010,2)"); err != nil {
		return c, err
	}
	var revision int64
	if err = tx.QueryRow(ctx, "SELECT revision FROM ops.latest WHERE channel=$1", c.Channel).Scan(&revision); err != nil {
		return c, err
	}
	if revision != c.Revision {
		return c, stale
	}
	f, u := c.Features, c.Update
	row := tx.QueryRow(ctx, `INSERT INTO ops.releases(channel,notice,publishing,team_creation,cloud_backup,weather,code,name,minimum,url,notes)
 VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11) RETURNING `+rollout.Fields,
		c.Channel, c.Notice, f.Publishing, f.TeamCreation, f.CloudBackup, f.Weather, u.Code, u.Name, u.Minimum, u.URL, u.Notes)
	next, err := rollout.Read(row)
	if err != nil {
		return c, err
	}
	return next, tx.Commit(ctx)
}

// Re-encoding typed input and comparing the key structure rejects partial
// settings. Missing boolean fields must never silently turn features off.
func (a *server) publish(w http.ResponseWriter, r *http.Request) {
	var raw json.RawMessage
	if !read(w, r, &raw) {
		return
	}
	c, ok := parseConfig(raw)
	if !ok {
		fail(w, 400, "invalid_config")
		return
	}
	if c.Channel == "preview" && c.Update.URL != "" {
		stat, err := os.Lstat(filepath.Join(a.packages, fmt.Sprintf("ridge-%d.apk", c.Update.Code)))
		if err != nil || !stat.Mode().IsRegular() || stat.Size() < 1 {
			fail(w, 422, "package_missing")
			return
		}
	}
	next, err := a.appendConfig(r.Context(), c)
	if errors.Is(err, stale) {
		fail(w, 409, "stale_revision")
		return
	}
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, next)
}
func parseConfig(raw []byte) (rollout.Config, bool) {
	var c rollout.Config
	var m map[string]any
	if !unambiguous(raw) || json.Unmarshal(raw, &c) != nil || !c.Valid() || json.Unmarshal(raw, &m) != nil {
		return c, false
	}
	normalized, _ := json.Marshal(c)
	var fields map[string]any
	if json.Unmarshal(normalized, &fields) != nil {
		return c, false
	}
	// publishedAt is server generated and may differ in formatting.
	delete(fields, "publishedAt")
	delete(m, "publishedAt")
	want, _ := json.Marshal(fields)
	got, _ := json.Marshal(m)
	return c, string(want) == string(got)
}

var reportOffset = regexp.MustCompile("^offset=(0|[1-9][0-9]{0,8})$")

func (a *server) reports(w http.ResponseWriter, r *http.Request) {
	offset, _ := strconv.Atoi(r.URL.Query().Get("offset"))
	var raw []byte
	err := a.db.QueryRow(r.Context(), `SELECT json_build_object(
 'pendingTotal',count(*) FILTER (WHERE NOT hidden),
 'hiddenTotal',count(*) FILTER (WHERE hidden),
 'reports',coalesce(json_agg(json_build_object(
  'id',id::text,'body',body,'count',total,'comment',comment,'hidden',hidden,'createdAt',created_at,'photos',photos)
  ORDER BY hidden,last_at DESC,id DESC) FILTER (WHERE n>$1::bigint AND n<=$1+100),'[]'::json)) FROM
 (SELECT *,row_number() OVER(PARTITION BY hidden ORDER BY last_at DESC,id DESC) AS n FROM ops.review_queue) t`, offset).Scan(&raw)
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, json.RawMessage(raw))
}
func (a *server) review(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID     string `json:"id"`
		Action string `json:"action"`
		Count  *int   `json:"count"`
	}
	if !read(w, r, &in) {
		return
	}
	id, e := strconv.ParseInt(in.ID, 10, 64)
	if e != nil || id < 1 || strconv.FormatInt(id, 10) != in.ID || in.Count == nil || *in.Count < 0 ||
		(in.Action != "hide" && in.Action != "restore" && in.Action != "dismiss") {
		fail(w, 400, "invalid_request")
		return
	}
	var ok bool
	if a.db.QueryRow(r.Context(), "SELECT ops.moderate($1,$2,$3)", id, in.Action, *in.Count).Scan(&ok) != nil {
		fail(w, 503, "unavailable")
		return
	}
	if !ok {
		fail(w, 409, "stale_report")
		return
	}
	respond(w, 204, nil)
}

var photoPath = regexp.MustCompile(`^/admin/reports/([1-9][0-9]{0,18})/photos/([0-8])$`)

func (a *server) photo(w http.ResponseWriter, r *http.Request) {
	m := photoPath.FindStringSubmatch(r.URL.Path)
	if m == nil {
		fail(w, 404, "missing")
		return
	}
	id, err := strconv.ParseInt(m[1], 10, 64)
	if err != nil {
		fail(w, 404, "missing")
		return
	}
	var body []byte
	if a.db.QueryRow(r.Context(), "SELECT jpeg FROM ops.review_photos WHERE message=$1 AND position=$2", id, int(m[2][0]-'0')).Scan(&body) != nil {
		fail(w, 404, "missing")
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Write(body)
}
