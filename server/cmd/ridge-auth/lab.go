//go:build ridgelab

// A dedicated binary. It neither reads production settings nor calls a carrier.
package main

import (
	"context"
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"regexp"
	"strings"
	"syscall"
	"time"
)

const labDSN = "host=/run/ridge-lab-db port=55432 dbname=ridge user=ridge_auth sslmode=disable"
const labLogin = "/v1/auth/invite"
const labDownload = "/install/"

var inviteFormat = regexp.MustCompile("^[A-HJ-NP-Z2-9]{24}$")
var numberFormat = regexp.MustCompile("^[0-9]{4}$")

type invitation struct {
	alias string
	sum   []byte
}
type labServer struct {
	api         *authAPI
	invitations []invitation
	packageHash []byte
	packagePath string
}

func parseInvites(raw string) ([]invitation, error) {
	var result []invitation
	seen := make(map[string]bool)
	for _, line := range strings.Split(strings.TrimSpace(raw), "\n") {
		alias, encoded, ok := strings.Cut(line, " ")
		hash, err := hex.DecodeString(encoded)
		if !ok || !numberFormat.MatchString(alias) || seen[alias] || err != nil || len(hash) != 32 || seen[string(hash)] || len(result) >= 32 {
			return nil, errors.New("invalid invite configuration")
		}
		seen[alias], seen[string(hash)] = true, true
		result = append(result, invitation{alias, hash})
	}
	return result, nil
}
func (l *labServer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	if r.URL.RawPath != "" || r.URL.RawQuery != "" || r.URL.ForceQuery || r.Header.Get("Content-Encoding") != "" {
		problem(w, 400, "invalid_request")
		return
	}
	switch r.URL.Path {
	case mePath, logoutPath, reportPath, backupPath, configPrefix + "preview", "/readyz":
		l.api.ServeHTTP(w, r)
	case labLogin:
		if r.Method != "POST" {
			problem(w, 405, "method")
			return
		}
		if !l.api.limiter.allowed(r.Header.Get("X-Ridge-Peer"), verifyPath, time.Now()) {
			w.Header().Set("Retry-After", "60")
			problem(w, 429, "rate_limited")
			return
		}
		select {
		case l.api.slots <- struct{}{}:
			defer func() { <-l.api.slots }()
		default:
			fail(w, unavailable)
			return
		}
		var in struct {
			Code string `json:"code"`
		}
		if !readJSON(w, r, &in) {
			return
		}
		hash := digest(in.Code)
		var alias string
		for _, item := range l.invitations {
			if subtle.ConstantTimeCompare(hash, item.sum) == 1 {
				alias = item.alias
			}
		}
		if alias == "" || !inviteFormat.MatchString(in.Code) {
			fail(w, denied)
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 4*time.Second)
		defer cancel()
		// A stable, non-phone identity permits invite rotation without losing history.
		s, err := l.api.store.issueSession(ctx, l.api.store.key("lab/v1/"+alias), alias)
		if err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, s)
	default:
		if (r.Method == "GET" || r.Method == "HEAD") && strings.HasPrefix(r.URL.Path, labDownload) &&
			subtle.ConstantTimeCompare(l.packageHash, digest(strings.TrimPrefix(r.URL.Path, labDownload))) == 1 {
			file, err := os.Open(l.packagePath)
			if err == nil {
				defer file.Close()
				stat, err := file.Stat()
				if err == nil && stat.Mode().IsRegular() && time.Now().Before(stat.ModTime().Add(7*24*time.Hour)) {
					w.Header().Set("Content-Type", "application/vnd.android.package-archive")
					w.Header().Set("Content-Disposition", `attachment; filename="RIDGE-lab.apk"`)
					http.ServeContent(w, r, "RIDGE-lab.apk", stat.ModTime(), file)
					return
				}
			}
		}
		problem(w, 404, "missing")
	}
}
func runLab() error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	key, err := hex.DecodeString(readCredential("lab-key"))
	if err != nil || len(key) != 32 {
		return errors.New("lab key missing")
	}
	invites, err := parseInvites(readCredential("invites"))
	if err != nil {
		return err
	}
	download, err := hex.DecodeString(readCredential("download"))
	if err != nil || len(download) != 32 {
		return errors.New("download configuration missing")
	}
	db, err := openDatabase(ctx, labDSN)
	if err != nil {
		return errors.New("invalid lab database")
	}
	defer db.Close()
	api := &authAPI{store: store{db, key}, slots: make(chan struct{}, 6)}
	var isolated bool
	if db.QueryRow(ctx, `SELECT current_setting('cluster_name')='ridge_lab' AND current_database()='ridge' AND current_setting('port')='55432' AND inet_server_addr() IS NULL`).Scan(&isolated) != nil || !isolated || !api.store.ready(ctx) {
		return errors.New("isolated lab database unavailable")
	}
	ln, err := socket()
	if err != nil {
		return errors.New("lab socket unavailable")
	}
	defer ln.Close()
	if ln.Addr().String() != "/run/ridge-lab.sock" {
		return errors.New("incorrect lab socket")
	}
	srv := &http.Server{Handler: &labServer{api, invites, download, "/opt/ridge-lab/preview.apk"}, ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 18 * time.Second, WriteTimeout: 10 * time.Minute, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192}
	done := make(chan error, 1)
	go func() { done <- srv.Serve(ln) }()
	ticker := time.NewTicker(6 * time.Hour)
	defer ticker.Stop()
	for {
		select {
		case <-done:
			return errors.New("lab listener stopped")
		case <-ctx.Done():
			timeout, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			defer cancel()
			return srv.Shutdown(timeout)
		case <-ticker.C:
			_, _ = db.Exec(ctx, "SELECT auth.prune_expired()")
			_, _ = db.Exec(ctx, "SELECT ops.prune()")
		}
	}
}
func main() {
	if err := runLab(); err != nil {
		log.Fatal(err)
	}
}
