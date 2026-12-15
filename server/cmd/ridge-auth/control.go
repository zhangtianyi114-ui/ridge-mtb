package main

import (
	"context"
	"net/http"
	"ridge/internal/rollout"
	"strings"
	"time"
)

const configPrefix = "/v1/app/config/"
const checkWeatherPath = "/internal/weather"
const pulsePath = "/v1/app/pulse"

func (a *authAPI) config(w http.ResponseWriter, r *http.Request) {
	c, err := rollout.Latest(r.Context(), a.store.db, strings.TrimPrefix(r.URL.Path, configPrefix))
	if err != nil || !c.Valid() {
		fail(w, unavailable)
		return
	}
	reply(w, 200, c)
}
func (a *authAPI) pulse(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Installation string `json:"installation"`
		Channel      string `json:"channel"`
		Code         int    `json:"code"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if !clientID.MatchString(in.Installation) || !rollout.Channel(in.Channel) || in.Code < 1 || in.Code > 2100000000 {
		problem(w, 400, "invalid_request")
		return
	}
	tag := a.store.key("installation/v1/" + in.Installation)
	_, err := a.store.db.Exec(r.Context(), `INSERT INTO ops.visits(tag,channel,code) VALUES ($1,$2,$3)
 ON CONFLICT(day,tag) DO UPDATE SET code=excluded.code,channel=excluded.channel
 WHERE (ops.visits.code,ops.visits.channel) IS DISTINCT FROM (excluded.code,excluded.channel)`, tag, in.Channel, in.Code)
	if err != nil {
		fail(w, err)
		return
	}
	reply(w, 204, nil)
}

// Existing installations had no channel header. They were preview builds.
// A channel is a distribution label, never an identity or authorization grant.
func (a *authAPI) canWrite(w http.ResponseWriter, r *http.Request, key string) bool {
	ch := r.Header.Get("X-Ridge-Channel")
	if len(r.Header.Values("X-Ridge-Channel")) > 1 {
		problem(w, 400, "invalid_channel")
		return false
	}
	if ch == "" {
		ch = "preview"
	}
	if !rollout.Channel(ch) {
		problem(w, 400, "invalid_channel")
		return false
	}
	c, err := rollout.Latest(r.Context(), a.store.db, ch)
	if err != nil {
		fail(w, unavailable)
		return false
	}
	f := c.Features
	if key == "publishing" && f.Publishing || key == "teamCreation" && f.TeamCreation || key == "cloudBackup" && f.CloudBackup || key == "weather" && f.Weather {
		return true
	}
	problem(w, 503, "feature_paused")
	return false
}

type activityKey struct{}
type activityResponse struct {
	http.ResponseWriter
	account string
	success bool
}

func (w *activityResponse) WriteHeader(code int) {
	w.success = code >= 200 && code < 300
	w.ResponseWriter.WriteHeader(code)
}
func recordIdentity(ctx context.Context, id string) {
	if h, _ := ctx.Value(activityKey{}).(*activityResponse); h != nil {
		h.account = id
	}
}
func (a *authAPI) trackRequest(w http.ResponseWriter, r *http.Request, ctx context.Context) {
	h := &activityResponse{ResponseWriter: w}
	a.dispatch(h, r.WithContext(context.WithValue(ctx, activityKey{}, h)))
	if h.success && h.account != "" && r.URL.Path != closeAccountPath {
		// Metrics failures must not turn a successful request into a failed one.
		write, done := context.WithTimeout(ctx, 250*time.Millisecond)
		defer done()
		_, _ = a.store.db.Exec(write, "INSERT INTO ops.activity(account_id) VALUES($1) ON CONFLICT DO NOTHING", h.account)
	}
}
