package main

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"net/netip"
	"strings"
	"sync"
	"time"
)

const (
	startPath  = "/v1/auth/fusion/start"
	verifyPath = "/v1/auth/fusion/verify"
	mePath     = "/v1/auth/me"
	logoutPath = "/v1/auth/logout"
)

type attempts struct {
	start, verify, other, visits int
}
type limiter struct {
	sync.Mutex
	until   time.Time
	buckets map[netip.Addr]attempts
}

func (l *limiter) allowed(ip, path string, now time.Time) bool {
	addr, err := netip.ParseAddr(ip)
	if err != nil {
		return false
	}
	addr = addr.Unmap()
	if addr.Is6() {
		addr = netip.PrefixFrom(addr, 64).Masked().Addr()
	}
	l.Lock()
	defer l.Unlock()
	if !now.Before(l.until) {
		l.until = now.Add(time.Minute)
		l.buckets = make(map[netip.Addr]attempts)
	}
	n, ok := l.buckets[addr]
	if !ok && len(l.buckets) >= 4096 {
		return false
	}
	switch path {
	case pulsePath:
		n.visits++
	case startPath, sendPath:
		n.start++
	case verifyPath, checkPath:
		n.verify++
	default:
		n.other++
	}
	l.buckets[addr] = n
	switch path {
	case pulsePath:
		return n.visits <= 10
	case startPath, sendPath:
		return n.start <= 3
	case verifyPath, checkPath:
		return n.verify <= 6
	default:
		return n.other <= 60
	}
}

type authAPI struct {
	store    store
	provider provider
	sms      smsProvider
	limiter  limiter
	slots    chan struct{}
}

func reply(w http.ResponseWriter, status int, v any) {
	w.WriteHeader(status)
	if v != nil {
		_ = json.NewEncoder(w).Encode(v)
	}
}
func problem(w http.ResponseWriter, status int, s string) {
	reply(w, status, map[string]string{"error": s})
}
func fail(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, denied):
		problem(w, 401, "unauthorized")
	case errors.Is(err, throttled):
		w.Header().Set("Retry-After", "60")
		problem(w, 429, "rate_limited")
	case errors.Is(err, daily):
		problem(w, 429, "daily_limit")
	case errors.Is(err, full):
		problem(w, 503, "preview_closed")
	default:
		problem(w, 503, "temporarily_unavailable")
	}
}
func (a *authAPI) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Cache-Control", "private, no-store")
	h.Set("Content-Type", "application/json; charset=utf-8")
	h.Set("X-Content-Type-Options", "nosniff")
	if r.URL.RawPath != "" || r.URL.RawQuery != "" || r.URL.ForceQuery || r.Header.Get("Content-Encoding") != "" {
		problem(w, 400, "invalid_request")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	if r.URL.Path == "/readyz" && r.Method == "GET" {
		if a.store.ready(ctx) {
			reply(w, 200, map[string]string{"status": "ready"})
		} else {
			fail(w, unavailable)
		}
		return
	}
	expected := "POST"
	switch r.URL.Path {
	case startPath, verifyPath, logoutPath, sendPath, checkPath, clubPath, teamsPath, backupPath, reportPath, submissionPath, photoPath, profilePath, pulsePath, closeAccountPath, blocksPath:
	case mePath, checkWeatherPath, optionsPath, configPrefix + "preview", configPrefix + "china", configPrefix + "play", closePagePath:
		expected = "GET"
	default:
		problem(w, 404, "missing")
		return
	}
	if r.Method != expected {
		h.Set("Allow", expected)
		problem(w, 405, "method")
		return
	}
	// The server only listens on Caddy's private Unix socket. Caddy overwrites
	// this header with the direct peer IP instead of accepting a forwarded chain.
	if !a.limiter.allowed(r.Header.Get("X-Ridge-Peer"), r.URL.Path, time.Now()) {
		h.Set("Retry-After", "60")
		problem(w, 429, "rate_limited")
		return
	}
	select {
	case a.slots <- struct{}{}:
		defer func() { <-a.slots }()
	default:
		fail(w, unavailable)
		return
	}
	if r.URL.Path != pulsePath && r.URL.Path != closeAccountPath && r.URL.Path != blocksPath && r.URL.Path != profilePath && r.URL.Path != photoPath && r.URL.Path != backupPath && r.URL.Path != reportPath && r.URL.Path != submissionPath && r.URL.Path != teamsPath && r.URL.Path != clubPath && r.URL.Path != verifyPath && r.URL.Path != sendPath && r.URL.Path != checkPath && (r.ContentLength != 0 || len(r.TransferEncoding) != 0) {
		problem(w, 400, "unexpected_body")
		return
	}
	a.trackRequest(w, r, ctx)
}
func (a *authAPI) dispatch(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	switch r.URL.Path {
	case configPrefix + "preview", configPrefix + "china", configPrefix + "play":
		a.config(w, r)
	case checkWeatherPath:
		if a.canWrite(w, r, "weather") {
			reply(w, 204, nil)
		}
	case pulsePath:
		a.pulse(w, r)
	case closePagePath:
		a.closePage(w, r)
	case closeAccountPath:
		a.closeAccount(w, r)
	case blocksPath:
		a.blocks(w, r)
	case profilePath:
		a.profile(w, r.WithContext(ctx))
	case photoPath:
		a.photo(w, r.WithContext(ctx))
	case submissionPath:
		a.submissions(w, r)
	case backupPath, reportPath:
		a.backup(w, r.WithContext(ctx))
	case teamsPath:
		a.teams(w, r.WithContext(ctx))
	case clubPath:
		a.club(w, r.WithContext(ctx))
	case optionsPath:
		m, e := a.store.available(ctx)
		if e != nil {
			fail(w, e)
			return
		}
		m.SMS = m.SMS && a.sms != nil
		m.Fusion = m.Fusion && a.provider != nil
		reply(w, 200, m)
	case sendPath, checkPath:
		a.smsAuth(w, r.WithContext(ctx))
	case startPath:
		if a.provider == nil {
			fail(w, unavailable)
			return
		}
		flow := opaque()
		if err := a.store.reserve(ctx, flow); err != nil {
			fail(w, err)
			return
		}
		token, err := a.provider.issue(ctx)
		if err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, map[string]any{"flowId": flow, "authToken": token, "expiresIn": 900})
	case verifyPath:
		var body struct {
			Flow  string `json:"flowId"`
			Proof string `json:"verifyToken"`
		}
		if !readJSON(w, r, &body) {
			return
		}
		if !validOpaque(body.Flow) || !validProof(body.Proof) {
			problem(w, 400, "invalid_request")
			return
		}
		if a.provider == nil {
			fail(w, unavailable)
			return
		}
		if err := a.store.consume(ctx, body.Flow, body.Proof); err != nil {
			fail(w, err)
			return
		}
		phone, err := a.provider.verify(ctx, body.Proof)
		if err != nil {
			fail(w, err)
			return
		}
		active, err := a.store.login(ctx, phone)
		if err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, active)
	case mePath, logoutPath:
		value := r.Header.Get("Authorization")
		token, ok := strings.CutPrefix(value, "Bearer ")
		if !ok || len(r.Header.Values("Authorization")) != 1 || !validOpaque(token) {
			fail(w, denied)
			return
		}
		if r.URL.Path == logoutPath {
			if err := a.store.logout(ctx, token); err != nil {
				fail(w, err)
				return
			}
			reply(w, 204, nil)
			return
		}
		profile, err := a.store.current(ctx, token)
		if err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, profile)
	}
}
func validProof(s string) bool {
	if len(s) == 0 || len(s) > 8192 {
		return false
	}
	for _, v := range s {
		if v < 33 || v > 126 {
			return false
		}
	}
	return true
}

func readJSON(w http.ResponseWriter, r *http.Request, dst any) bool {
	typ, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || typ != "application/json" {
		problem(w, 415, "json_required")
		return false
	}
	d := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<10))
	d.DisallowUnknownFields()
	if d.Decode(dst) != nil || d.Decode(new(any)) != io.EOF {
		problem(w, 400, "invalid_request")
		return false
	}
	return true
}
