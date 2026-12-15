// Standalone authentication process. Never links a mock provider into the binary.
package main

import (
	"context"
	"encoding/hex"
	"errors"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

func openDatabase(ctx context.Context, dsn string) (*pgxpool.Pool, error) {
	cfg, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		return nil, err
	}
	cfg.MaxConns = 4
	cfg.MinConns = 0
	cfg.MaxConnIdleTime = 2 * time.Minute
	cfg.ConnConfig.ConnectTimeout = 2 * time.Second
	cfg.ConnConfig.RuntimeParams["application_name"] = "ridge-auth"
	cfg.ConnConfig.RuntimeParams["statement_timeout"] = "1500"
	return pgxpool.NewWithConfig(ctx, cfg)
}
func readCredential(name string) string {
	dir := os.Getenv("CREDENTIALS_DIRECTORY")
	if !filepath.IsAbs(dir) {
		return ""
	}
	raw, err := os.ReadFile(filepath.Join(dir, name))
	if err != nil || len(raw) > 8192 {
		return ""
	}
	return strings.TrimSpace(string(raw))
}
func socket() (net.Listener, error) {
	if os.Getenv("LISTEN_FDS") == "1" && os.Getenv("LISTEN_PID") == strconv.Itoa(os.Getpid()) {
		f := os.NewFile(3, "ridge-auth.socket")
		if f == nil {
			return nil, errors.New("missing socket")
		}
		defer f.Close()
		listener, err := net.FileListener(f)
		if err != nil {
			return nil, err
		}
		if listener.Addr().Network() != "unix" {
			listener.Close()
			return nil, errors.New("unix socket required")
		}
		return listener, nil
	}
	if path := os.Getenv("RIDGE_AUTH_SOCKET"); filepath.IsAbs(path) {
		return net.Listen("unix", path)
	}
	return nil, errors.New("missing socket")
}
func run() error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer stop()
	secret, err := hex.DecodeString(readCredential("phone-key"))
	id, key := readCredential("access-id"), readCredential("access-secret")
	if err != nil || len(secret) != 32 {
		return errors.New("missing RIDGE authentication credentials")
	}
	dsn := os.Getenv("RIDGE_AUTH_DATABASE")
	if dsn == "" {
		dsn = "host=/run/postgresql dbname=ridge user=ridge_auth sslmode=disable"
	}
	pool, err := openDatabase(ctx, dsn)
	if err != nil {
		return errors.New("invalid authentication database configuration")
	}
	defer pool.Close()
	api := &authAPI{store: store{pool, secret}, slots: make(chan struct{}, 12)}
	if id != "" && key != "" {
		client := newAliyun(id, key, readCredential("sts-token"))
		api.provider = client
		if os.Getenv("RIDGE_SMS_ENABLED") == "1" {
			api.sms = client
		}
	} else {
		log.Print("Sign-in disabled until provider is configured")
	}
	if !api.store.ready(ctx) {
		return errors.New("authentication database not ready")
	}
	go func() {
		ticker := time.NewTicker(6 * time.Hour)
		defer ticker.Stop()
		for {
			if _, err := pool.Exec(ctx, "SELECT auth.prune_expired()"); err != nil && ctx.Err() == nil {
				log.Print("Expired record cleanup failed")
			}
			if _, err := pool.Exec(ctx, "SELECT ops.prune()"); err != nil && ctx.Err() == nil {
				log.Print("Activity retention cleanup failed")
			}
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
			}
		}
	}()
	ln, err := socket()
	if err != nil {
		return errors.New("authentication socket unavailable")
	}
	defer ln.Close()
	srv := &http.Server{Handler: api, ReadTimeout: 4 * time.Second, ReadHeaderTimeout: 3 * time.Second,
		WriteTimeout: 13 * time.Second, IdleTimeout: 40 * time.Second, MaxHeaderBytes: 8 << 10}
	done := make(chan error, 1)
	go func() { done <- srv.Serve(ln) }()
	log.Print("RIDGE authentication ready")
	select {
	case <-done:
		return errors.New("authentication listener stopped")
	case <-ctx.Done():
		shutdown, cancel := context.WithTimeout(context.Background(), 11*time.Second)
		defer cancel()
		return srv.Shutdown(shutdown)
	}
}
func main() {
	if err := run(); err != nil {
		log.Fatal(err)
	}
}
