package main

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
)

const defaultLimit = 20

type payload struct {
	data []byte
	tag  string
}
type frontPage struct {
	mu    sync.Mutex
	until time.Time
	saved payload
}

func (a *api) read(ctx context.Context, q query) (payload, error) {
	var cache *frontPage
	// Open/closed, withdrawn and expired entries must change on the next request.
	if q.kind == "posts" && q.id == 0 && q.before == 0 && q.limit == defaultLimit {
		cache = &a.hot
		cache.mu.Lock()
		defer cache.mu.Unlock()
		if time.Now().Before(cache.until) {
			return cache.saved, nil
		}
	}
	data, err := a.load(ctx, q)
	if err != nil {
		return payload{}, err
	}
	p := payload{data: data, tag: fmt.Sprintf(`W/"%x"`, sha256.Sum256(data))}
	if cache != nil {
		cache.saved = p
		cache.until = time.Now().Add(8 * time.Second)
	}
	return p, nil
}
func positive(value string) (int64, bool) {
	if value == "" || value[0] < '1' || value[0] > '9' {
		return 0, false
	}
	n, err := strconv.ParseInt(value, 10, 64)
	return n, err == nil && n > 0
}
func parseQuery(path, raw string) (query, int) {
	q := query{limit: defaultLimit}
	suffix := ""
	switch {
	case path == "/v1/trails" || strings.HasPrefix(path, "/v1/trails/"):
		q.kind = "trails"
		suffix = strings.TrimPrefix(path, "/v1/trails")
	case path == "/v1/community/posts" || strings.HasPrefix(path, "/v1/community/posts/"):
		q.kind = "posts"
		suffix = strings.TrimPrefix(path, "/v1/community/posts")
	default:
		return q, 404
	}
	if suffix != "" {
		id, ok := positive(suffix[1:])
		if !ok {
			return q, 404
		}
		if raw != "" {
			return q, 400
		}
		q.id = id
		return q, 0
	}
	if len(raw) > 128 {
		return q, 400
	}
	values, err := url.ParseQuery(raw)
	if err != nil {
		return q, 400
	}
	for k, v := range values {
		if len(v) != 1 {
			return q, 400
		}
		n, ok := positive(v[0])
		if !ok {
			return q, 400
		}
		switch k {
		case "park":
			if q.kind != "trails" || v[0] != "1" {
				return q, 400
			}
			q.parks = true
		case "limit":
			if n > 30 {
				return q, 400
			}
			q.limit = int(n)
		case "cursor":
			q.before = n
		default:
			return q, 400
		}
	}
	return q, 0
}
func matches(line, tag string) bool {
	for _, v := range strings.Split(line, ",") {
		v = strings.TrimSpace(v)
		if v == "*" || strings.TrimPrefix(v, "W/") == strings.TrimPrefix(tag, "W/") {
			return true
		}
	}
	return false
}
func problem(w http.ResponseWriter, status int) {
	w.Header().Set("Cache-Control", "no-store")
	if status == 503 {
		w.Header().Set("Retry-After", "2")
	}
	w.WriteHeader(status)
	fmt.Fprintf(w, `{"error":%q,"status":%d}`, http.StatusText(status), status)
}
func (a *api) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Content-Type", "application/json; charset=utf-8")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Cache-Control", "no-store")
	if r.Method != "GET" && r.Method != "HEAD" {
		h.Set("Allow", "GET, HEAD")
		problem(w, 405)
		return
	}
	if r.ContentLength != 0 || len(r.TransferEncoding) != 0 || r.URL.RawPath != "" {
		problem(w, 400)
		return
	}
	if r.URL.Path == "/health" {
		if r.URL.RawQuery != "" {
			problem(w, 400)
			return
		}
		fmt.Fprint(w, `{"service":"ridge","status":"ok"}`)
		return
	}
	select {
	case a.slots <- struct{}{}:
		defer func() { <-a.slots }()
	default:
		problem(w, 503)
		return
	}
	if r.URL.Path == "/readyz" {
		if !a.ready(r.Context()) {
			problem(w, 503)
			return
		}
		fmt.Fprint(w, `{"status":"ready"}`)
		return
	}
	q, status := parseQuery(r.URL.Path, r.URL.RawQuery)
	if status != 0 {
		problem(w, status)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 1650*time.Millisecond)
	defer cancel()
	p, err := a.read(ctx, q)
	if errors.Is(err, pgx.ErrNoRows) {
		problem(w, 404)
		return
	}
	if err != nil {
		problem(w, 503)
		return
	}
	h.Set("Cache-Control", "public, no-cache, must-revalidate")
	h.Set("ETag", p.tag)
	if matches(r.Header.Get("If-None-Match"), p.tag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	h.Set("Content-Length", strconv.Itoa(len(p.data)))
	if r.Method != "HEAD" {
		_, _ = w.Write(p.data)
	}
}
