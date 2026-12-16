// Console traffic stays on a private Unix socket. The support script opens a
// loopback-only SSH tunnel and issues a short-lived bearer using the host key.
package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"embed"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"mime"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/jackc/pgx/v5/pgxpool"
)

//go:embed web/index.html web/style.css web/app.js web/trails.js
var assets embed.FS

const lifetime = 4 * time.Hour

type server struct {
	db       *pgxpool.Pool
	key      []byte
	packages string
}

func sign(key []byte, text string) string {
	m := hmac.New(sha256.New, key)
	m.Write([]byte("ridge-console-v1/" + text))
	return base64.RawURLEncoding.EncodeToString(m.Sum(nil))
}
func issue(key []byte, now time.Time) string {
	n := make([]byte, 16)
	rand.Read(n)
	s := strconv.FormatInt(now.Unix(), 10) + "." + hex.EncodeToString(n)
	return s + "." + sign(key, s)
}
func valid(key []byte, token string, now time.Time) bool {
	parts := strings.Split(token, ".")
	if len(key) != 32 || len(parts) != 3 || len(parts[1]) != 32 || len(parts[2]) != 43 {
		return false
	}
	t, err := strconv.ParseInt(parts[0], 10, 64)
	age := now.Sub(time.Unix(t, 0))
	return err == nil && age >= 0 && age < lifetime && hmac.Equal([]byte(sign(key, parts[0]+"."+parts[1])), []byte(parts[2]))
}
func respond(w http.ResponseWriter, code int, v any) {
	w.WriteHeader(code)
	if v != nil {
		_ = json.NewEncoder(w).Encode(v)
	}
}
func fail(w http.ResponseWriter, status int, message string) {
	respond(w, status, map[string]string{"error": message})
}

// Refuse ambiguous requests before unmarshalling into a typed configuration.
// These endpoints only accept objects of scalar values and nested objects.
func unambiguous(data []byte) bool {
	if !utf8.Valid(data) {
		return false
	}
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.UseNumber()
	var value func(depth int) bool
	value = func(depth int) bool {
		if depth > 4 {
			return false
		}
		v, e := dec.Token()
		if e != nil || v == nil {
			return false
		}
		d, nested := v.(json.Delim)
		if !nested {
			return depth != 0
		}
		if d != '{' {
			return false
		}
		seen := map[string]bool{}
		for dec.More() {
			raw, e := dec.Token()
			k, ok := raw.(string)
			if e != nil || !ok || seen[k] {
				return false
			}
			seen[k] = true
			if !value(depth + 1) {
				return false
			}
		}
		end, e := dec.Token()
		return e == nil && end == json.Delim('}')
	}
	if !value(0) {
		return false
	}
	_, err := dec.Token()
	return err == io.EOF
}
func read(w http.ResponseWriter, r *http.Request, dst any) bool {
	typ, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || typ != "application/json" {
		fail(w, 415, "json_required")
		return false
	}
	limit := int64(16384)
	if r.URL.Path == "/admin/trails" {
		limit = 2 << 20
	}
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
	if _, tooLarge := err.(*http.MaxBytesError); tooLarge {
		fail(w, 413, "too_large")
		return false
	}
	if err != nil || !unambiguous(data) {
		fail(w, 400, "invalid_request")
		return false
	}
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	if dec.Decode(dst) != nil || dec.Decode(new(any)) != io.EOF {
		fail(w, 400, "invalid_request")
		return false
	}
	return true
}

func (a *server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Cache-Control", "no-store")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("Cross-Origin-Resource-Policy", "same-origin")
	h.Set("X-Frame-Options", "DENY")
	h.Set("Content-Security-Policy", "default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; img-src blob:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
	h.Set("Content-Type", "application/json; charset=utf-8")
	hostname, _, e := net.SplitHostPort(r.Host)
	if e != nil {
		hostname = r.Host
	}
	if hostname != "127.0.0.1" && hostname != "localhost" {
		fail(w, 403, "not_local")
		return
	}
	if o := r.Header.Get("Origin"); o != "" && o != "http://"+r.Host {
		fail(w, 403, "invalid_origin")
		return
	}
	pageQuery := r.Method == "GET" && (r.URL.Path == reviewsPath || r.URL.Path == "/admin/reports" || r.URL.Path == "/admin/trails") && reportOffset.MatchString(r.URL.RawQuery)
	if r.URL.RawPath != "" || (r.URL.RawQuery != "" && !pageQuery) || r.URL.ForceQuery || r.Header.Get("Content-Encoding") != "" ||
		(r.Method != "POST" && (r.ContentLength != 0 || len(r.TransferEncoding) > 0)) {
		fail(w, 400, "invalid_request")
		return
	}
	path := r.URL.Path
	if r.Method == "GET" && (path == "/" || path == "/style.css" || path == "/app.js" || path == "/trails.js") {
		if path == "/" {
			path = "/index.html"
		}
		b, err := assets.ReadFile("web" + path)
		if err != nil {
			fail(w, 404, "missing")
			return
		}
		h.Set("Content-Type", map[string]string{"/index.html": "text/html", "/app.js": "text/javascript", "/trails.js": "text/javascript", "/style.css": "text/css"}[path]+"; charset=utf-8")
		w.Write(b)
		return
	}
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !ok || len(r.Header.Values("Authorization")) != 1 || !valid(a.key, token, time.Now()) {
		fail(w, 401, "unauthorized")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
	defer cancel()
	r = r.WithContext(ctx)
	switch {
	case path == reviewsPath && (r.Method == "GET" || r.Method == "POST"):
		a.reviewRoutes(w, r)
	case path == "/admin/trails" && r.Method == "GET":
		a.parks(w, r)
	case path == "/admin/trails" && r.Method == "POST":
		a.changePark(w, r)
	case strings.HasPrefix(path, "/admin/trails/") && r.Method == "GET":
		a.parkDetail(w, r)
	case path == "/admin/overview" && r.Method == "GET":
		a.overview(w, r)
	case path == "/admin/config" && r.Method == "GET":
		a.configs(w, r)
	case path == "/admin/config" && r.Method == "POST":
		a.publish(w, r)
	case path == "/admin/reports" && r.Method == "GET":
		a.reports(w, r)
	case path == "/admin/reports" && r.Method == "POST":
		a.review(w, r)
	case strings.HasPrefix(path, "/admin/reports/") && r.Method == "GET":
		a.photo(w, r)
	default:
		fail(w, 404, "missing")
	}
}
func run() error {
	mode := len(os.Args) == 2 && os.Args[1] == "token"
	file := filepath.Join(os.Getenv("CREDENTIALS_DIRECTORY"), "console-key")
	if mode {
		file = "/etc/ridge-console/console-key"
	}
	key, err := os.ReadFile(file)
	if err != nil || len(key) != 32 {
		return fmt.Errorf("management credential unavailable")
	}
	if mode {
		fmt.Println(issue(key, time.Now()))
		return nil
	}
	if os.Getenv("LISTEN_FDS") != "1" || os.Getenv("LISTEN_PID") != strconv.Itoa(os.Getpid()) {
		return fmt.Errorf("systemd socket required")
	}
	f := os.NewFile(3, "ridge-console.socket")
	listener, err := net.FileListener(f)
	f.Close()
	if err != nil || listener.Addr().Network() != "unix" {
		return fmt.Errorf("requires Unix socket")
	}
	defer listener.Close()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	cfg, err := pgxpool.ParseConfig("host=/run/postgresql dbname=ridge user=ridge_console sslmode=disable")
	if err != nil {
		return fmt.Errorf("database configuration")
	}
	cfg.MaxConns = 3
	cfg.MinConns = 0
	db, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		return fmt.Errorf("database unavailable")
	}
	defer db.Close()
	var ok bool
	if db.QueryRow(ctx, "SELECT current_user='ridge_console' AND count(*)=3 FROM ops.latest").Scan(&ok) != nil || !ok {
		return fmt.Errorf("configuration unavailable")
	}
	srv := http.Server{Handler: &server{db, key, "/var/lib/ridge-packages/releases"}, ReadTimeout: 5 * time.Second, WriteTimeout: 10 * time.Second, IdleTimeout: 40 * time.Second, MaxHeaderBytes: 8192}
	done := make(chan error, 1)
	go func() { done <- srv.Serve(listener) }()
	select {
	case <-ctx.Done():
		deadline, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		return srv.Shutdown(deadline)
	case e := <-done:
		return e
	}
}
func main() {
	if err := run(); err != nil {
		log.Fatal(err)
	}
}
