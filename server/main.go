package main

import (
	"context"
	"errors"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

func database(ctx context.Context, dsn string) (*pgxpool.Pool, error) {
	cfg, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		return nil, err
	}
	cfg.MaxConns = 6
	cfg.MinConns = 0
	cfg.MaxConnIdleTime = 3 * time.Minute
	cfg.MaxConnLifetime = 35 * time.Minute
	cfg.MaxConnLifetimeJitter = 5 * time.Minute
	cfg.ConnConfig.ConnectTimeout = 2 * time.Second
	cfg.ConnConfig.RuntimeParams["statement_timeout"] = "1200"
	cfg.ConnConfig.RuntimeParams["default_transaction_read_only"] = "on"
	cfg.ConnConfig.RuntimeParams["application_name"] = "ridge-api"
	return pgxpool.NewWithConfig(ctx, cfg)
}

func listener() (net.Listener, error) {
	if os.Getenv("LISTEN_FDS") == "1" && os.Getenv("LISTEN_PID") == strconv.Itoa(os.Getpid()) {
		f := os.NewFile(3, "ridge-api.socket")
		if f == nil {
			return nil, errors.New("missing socket")
		}
		defer f.Close()
		return net.FileListener(f)
	}
	if path := os.Getenv("RIDGE_LOCAL_SOCKET"); path != "" {
		return net.Listen("unix", path)
	}
	return nil, errors.New("a systemd socket or RIDGE_LOCAL_SOCKET is required")
}

func run() error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	dsn := os.Getenv("RIDGE_DATABASE")
	if dsn == "" {
		dsn = "host=/run/postgresql dbname=ridge user=ridge_api sslmode=disable"
	}
	pool, err := database(ctx, dsn)
	if err != nil {
		return err
	}
	defer pool.Close()
	a := newAPI(pool)
	if !a.ready(ctx) {
		return errors.New("database preflight failed")
	}
	ln, err := listener()
	if err != nil {
		return err
	}
	defer ln.Close()
	srv := &http.Server{Handler: a, ReadHeaderTimeout: 3 * time.Second,
		ReadTimeout: 5 * time.Second, WriteTimeout: 5 * time.Second, IdleTimeout: 40 * time.Second,
		MaxHeaderBytes: 16 << 10}
	failures := make(chan error, 1)
	go func() { failures <- srv.Serve(ln) }()
	log.Print("RIDGE public catalog ready")
	select {
	case err = <-failures:
		return err
	case <-ctx.Done():
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		return srv.Shutdown(shutdown)
	}
}
func main() {
	if err := run(); err != nil {
		log.Fatal(err)
	}
}
