// Package main serves opt-in grid forecasts. Each configured channel has its
// own upstream, limits and memory cache. No rider account or track is needed.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"sync"
	"syscall"
	"time"
)

const path = "/v1/weather/hourly"
const lookupTimeout = 7 * time.Second

type cell struct {
	Lat int `json:"latE2"`
	Lon int `json:"lonE2"`
}
type forecast struct {
	body  []byte
	until time.Time
}
type entry struct {
	forecast
	status int
	ready  chan struct{}
}
type fetcher func(context.Context, cell) (forecast, error)
type service struct {
	mu      sync.Mutex
	items   map[cell]*entry
	spent   []time.Time
	now     func() time.Time
	fetch   fetcher
	timeout time.Duration
}

func newService(fetch fetcher) *service {
	return &service{items: make(map[cell]*entry), now: time.Now, fetch: fetch, timeout: lookupTimeout}
}

func parseCell(w http.ResponseWriter, r *http.Request) (cell, bool) {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 128))
	// Require exactly the two documented integer keys, with no case aliases,
	// duplicate coordinates, optional metadata, or location histories.
	if d, _ := dec.Token(); d != json.Delim('{') {
		return cell{}, false
	}
	var c cell
	var lat, lon bool
	for dec.More() {
		key, err := dec.Token()
		var n *int
		if err != nil || dec.Decode(&n) != nil || n == nil {
			return cell{}, false
		}
		switch {
		case key == "latE2" && !lat:
			c.Lat = *n
			lat = true
		case key == "lonE2" && !lon:
			c.Lon = *n
			lon = true
		default:
			return cell{}, false
		}
	}
	if d, _ := dec.Token(); d != json.Delim('}') || dec.Decode(new(any)) != io.EOF || !lat || !lon ||
		c.Lat < -9000 || c.Lat > 9000 || c.Lon < -18000 || c.Lon > 18000 {
		return cell{}, false
	}
	return c, true
}

func (s *service) serve(ctx context.Context, c cell) ([]byte, int) {
	if ctx.Err() != nil {
		return nil, http.StatusGatewayTimeout
	}
	s.mu.Lock()
	now := s.now()
	for k, v := range s.items {
		if v.status != 0 && !now.Before(v.until) {
			delete(s.items, k)
		}
	}
	v := s.items[c]
	if v == nil {
		for len(s.spent) > 0 && now.Sub(s.spent[0]) >= 24*time.Hour {
			s.spent = s.spent[1:]
		}
		n := len(s.spent)
		// Conservative caps apply independently, even to paid channels.
		if n >= 1500 || n >= 15 && now.Sub(s.spent[n-15]) < time.Minute || len(s.items) >= 256 {
			s.mu.Unlock()
			return nil, http.StatusTooManyRequests
		}
		s.spent = append(s.spent, now)
		v = &entry{ready: make(chan struct{})}
		s.items[c] = v
		// The initiating caller can also leave immediately. Cancellations never
		// cancel other riders waiting for the same forecast.
		go s.fill(c, v)
	}
	s.mu.Unlock()
	select {
	case <-ctx.Done():
		return nil, http.StatusGatewayTimeout
	case <-v.ready:
		if v.status == 200 && !s.now().Before(v.until) {
			return nil, http.StatusServiceUnavailable
		}
		return v.body, v.status
	}
}

func (s *service) fill(c cell, v *entry) {
	ctx, cancel := context.WithTimeout(context.Background(), s.timeout)
	defer cancel()
	result, err := s.fetch(ctx, c)
	s.mu.Lock()
	defer s.mu.Unlock()
	defer close(v.ready)
	now := s.now()
	v.until = now.Add(30 * time.Second)
	switch {
	case errors.Is(err, context.DeadlineExceeded) || ctx.Err() != nil:
		v.status = http.StatusGatewayTimeout
	case err != nil || len(result.body) == 0 || !now.Before(result.until):
		v.status = http.StatusServiceUnavailable
	default:
		v.forecast = result
		v.status = http.StatusOK
	}
}

type routes map[string]*service

func (h routes) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if r.URL.Path != path || r.URL.RawPath != "" || r.URL.RawQuery != "" || r.URL.ForceQuery {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	if r.Method != "POST" {
		w.Header().Set("Allow", "POST")
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}
	if r.Header.Get("Content-Type") != "application/json" || r.Header.Get("Content-Encoding") != "" {
		w.WriteHeader(http.StatusUnsupportedMediaType)
		return
	}
	channel := "preview" // older private builds omitted this header
	if values := r.Header.Values("X-Ridge-Channel"); len(values) > 0 {
		channel = values[0]
		if len(values) != 1 || channel != "preview" && channel != "china" && channel != "play" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
	}
	c, ok := parseCell(w, r)
	if !ok {
		w.WriteHeader(http.StatusBadRequest)
		return
	}
	service := h[channel]
	if service == nil {
		w.WriteHeader(http.StatusServiceUnavailable)
		_, _ = io.WriteString(w, `{"error":"weather_unavailable"}`)
		return
	}
	body, status := service.serve(r.Context(), c)
	if status == http.StatusTooManyRequests {
		w.Header().Set("Retry-After", "60")
	}
	w.WriteHeader(status)
	if status == http.StatusOK {
		_, _ = w.Write(body)
	}
}

func main() {
	handler, err := configure(os.Getenv("RIDGE_WEATHER_MODE"), os.Getenv("RIDGE_WEATHER_CHINA"), os.Getenv("RIDGE_WEATHER_PLAY"), os.Getenv("CREDENTIALS_DIRECTORY"))
	if err != nil {
		log.Fatal("invalid weather channel configuration or missing service credential")
	}
	if os.Getenv("LISTEN_FDS") != "1" || os.Getenv("LISTEN_PID") != strconv.Itoa(os.Getpid()) {
		log.Fatal("expected systemd socket")
	}
	f := os.NewFile(3, "ridge-weather.socket")
	listener, err := net.FileListener(f)
	_ = f.Close()
	if err != nil {
		log.Fatal("could not open weather socket")
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer stop()
	srv := &http.Server{Handler: handler, ReadHeaderTimeout: 2 * time.Second, ReadTimeout: 4 * time.Second, WriteTimeout: 10 * time.Second, IdleTimeout: 25 * time.Second, MaxHeaderBytes: 8192, ErrorLog: log.New(io.Discard, "", 0)}
	go func() {
		<-ctx.Done()
		drain, cancel := context.WithTimeout(context.Background(), 9*time.Second)
		defer cancel()
		_ = srv.Shutdown(drain)
	}()
	if err = srv.Serve(listener); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal("weather service failure")
	}
}
