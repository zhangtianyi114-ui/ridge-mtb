package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func response(status int, data []byte) *http.Response {
	return &http.Response{StatusCode: status, Body: io.NopCloser(bytes.NewReader(data)), Header: http.Header{"Content-Type": []string{"application/json; charset=utf-8"}}}
}
func fixedTime() time.Time { return testTime }
func lookup(h routes, channels ...string) *httptest.ResponseRecorder {
	r := httptest.NewRequest("POST", path, strings.NewReader(`{"latE2":1177,"lonE2":-345}`))
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Authorization", "private-test")
	r.Header.Set("Cookie", "test-cookie")
	for _, channel := range channels {
		r.Header.Add("X-Ridge-Channel", channel)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}
func TestChannelConfig(t *testing.T) {
	dir := t.TempDir()
	const play = "open-meteo-customer"
	const china = "local-licensed"
	for _, cfg := range [][3]string{{"", "", ""}, {"private-preview", china, ""}, {"private-preview", "", play}, {"licensed", "", ""},
		{"licensed", "unexpected", ""}, {"licensed", "", "unexpected"}, {"licensed", "", play}, {"licensed", china, play}} {
		if _, err := configure(cfg[0], cfg[1], cfg[2], dir); err == nil {
			t.Error("allowed incomplete or mixed mode", cfg)
		}
	}
	private, e := configure("private-preview", "", "", dir)
	if e != nil || len(private) != 1 || private["preview"] == nil {
		t.Fatal("preview not retained")
	}
	var hits atomic.Int32
	private["preview"].fetch = func(_ context.Context, _ cell) (forecast, error) {
		hits.Add(1)
		return forecast{[]byte("private"), time.Now().Add(time.Minute)}, nil
	}
	for _, ch := range []string{"china", "play"} {
		w := lookup(private, ch)
		if w.Code != 503 || w.Body.String() != `{"error":"weather_unavailable"}` {
			t.Error("missing channel", ch)
		}
	}
	for _, args := range [][]string{{""}, {"unknown"}, {"preview", "preview"}, {"china", "play"}, {"preview,china"}} {
		if lookup(private, args...).Code != 400 {
			t.Error("channel accepted", args)
		}
	}
	if hits.Load() != 0 || lookup(private).Body.String() != "private" || lookup(private, "preview").Code != 200 || hits.Load() != 1 {
		t.Fatal("private preview dispatch")
	}
	onlyChina, e := configure("licensed", china, "", dir)
	if e != nil || len(onlyChina) != 1 || onlyChina["china"] == nil || lookup(onlyChina, "play").Code != 503 ||
		lookup(onlyChina, "preview").Code != 503 || lookup(onlyChina).Code != 503 {
		t.Fatal("domestic mode failed closed")
	}
	file := filepath.Join(dir, credentialName)
	for _, raw := range []string{"", "embedded\nnewline", "\x00bad-placeholder", "quoted value", strings.Repeat("x", 257)} {
		if err := os.WriteFile(file, []byte(raw), 0600); err != nil {
			t.Fatal(err)
		}
		if _, err := configure("licensed", "", play, dir); err == nil {
			t.Error("invalid credential accepted")
		}
	}
	if os.WriteFile(file, []byte("test-only-value\n"), 0600) != nil {
		t.Fatal("fixture")
	}
	for _, mode := range []os.FileMode{0200, 0600, 0444, 0640, 0644} {
		if os.Chmod(file, mode) != nil {
			t.Fatal("fixture permissions")
		}
		if _, err := configure("licensed", "", play, dir); err == nil {
			t.Fatalf("unsafe permissions accepted %04o", mode)
		}
	}
	if os.Chmod(file, 0400) != nil {
		t.Fatal("fixture permissions")
	}
	if key, err := loadKey(dir); err != nil || key != "test-only-value" {
		t.Fatal("systemd credential mode rejected", err)
	}
	if os.Chmod(file, 0440) != nil {
		t.Fatal("ACL-like fixture permissions")
	}
	if key, err := loadKey(dir); err != nil || key != "test-only-value" {
		t.Fatal("systemd ACL credential mode rejected", err)
	}
	both, err := configure("licensed", china, play, dir)
	if err != nil || len(both) != 2 || both["china"] == nil || both["play"] == nil ||
		lookup(both).Code != 503 || lookup(both, "preview").Code != 503 {
		t.Fatal("licensed channels")
	}
	if os.Rename(file, file+".other") != nil || os.Symlink(file+".other", file) != nil {
		t.Fatal("fixture link")
	}
	if _, e := loadKey(dir); e == nil {
		t.Error("symlink accepted")
	}
}

func TestChannelCacheIsolation(t *testing.T) {
	h := routes{}
	var count atomic.Int32
	for _, channel := range []string{"china", "play"} {
		h[channel] = newService(func(context.Context, cell) (forecast, error) {
			count.Add(1)
			return forecast{[]byte(channel), time.Now().Add(time.Minute)}, nil
		})
	}
	for range 4 {
		for _, channel := range []string{"china", "play"} {
			if lookup(h, channel).Body.String() != channel {
				t.Error("channel cache mix")
			}
		}
	}
	if count.Load() != 2 {
		t.Fatal("wrong number of lookups")
	}
	h["china"] = newService(func(context.Context, cell) (forecast, error) { return forecast{}, errUpstream })
	if lookup(h, "china").Code != 503 || lookup(h, "play").Body.String() != "play" {
		t.Fatal("unavailable upstream crossed channels")
	}
}

func TestCustomerAndPreviewTransport(t *testing.T) {
	for _, key := range []string{"", "local-only+test_key"} {
		client := clientFor("")
		if client.Transport.(*http.Transport).Proxy != nil || client.Timeout > lookupTimeout {
			t.Fatal("unexpected proxy or timeout")
		}
		calls := 0
		client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
			calls++
			q := r.URL.Query()
			endpoint := previewEndpoint
			if key != "" {
				endpoint = customerEndpoint
			}
			if r.Method != "GET" || r.URL.Scheme+"://"+r.URL.Host+r.URL.Path != endpoint ||
				q.Get("apikey") != key || q.Has("apikey") != (key != "") || q.Get("latitude") != "11.77" ||
				q.Get("longitude") != "-3.45" || q.Get("forecast_hours") != "28" || q.Get("hourly") != fields ||
				q.Get("wind_speed_unit") != "kmh" || q.Get("timezone") != "auto" ||
				r.Header.Get("Authorization") != "" || r.Header.Get("Cookie") != "" {
				t.Error("unexpected provider request")
			}
			return response(200, encode(sample(28))), nil
		})
		s := newService(openMeteo(client, key, fixedTime))
		s.now = fixedTime
		w := lookup(routes{"play": s}, "play")
		if calls != 1 || w.Code != 200 || strings.Contains(w.Body.String(), "test_key") || strings.Contains(w.Body.String(), "issuer") {
			t.Fatal("unexpected provider response")
		}
	}
}

func TestNoRedirectOrDiagnosticDisclosure(t *testing.T) {
	client := clientFor("")
	const opaque = "test-only-marker"
	for _, problem := range []string{"redirect", "request", "quota", "size", "mime", "body"} {
		calls := 0
		client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
			calls++
			resp := response(200, []byte(opaque))
			switch problem {
			case "redirect":
				resp.StatusCode = 302
				resp.Header.Set("Location", "https://invalid.example/")
			case "request":
				return nil, fmt.Errorf("synthetic transport error %s", opaque)
			case "quota":
				resp.StatusCode = 429
			case "size":
				resp = response(200, bytes.Repeat([]byte("X"), maxResponse+1))
			case "mime":
				resp.Header.Set("Content-Type", "text/html")
			}
			return resp, nil
		})
		got, e := openMeteo(client, opaque, fixedTime)(context.Background(), cell{1177, -345})
		if calls != 1 || e == nil || len(got.body) != 0 || strings.Contains(e.Error(), opaque) || strings.Contains(e.Error(), "11.77") {
			t.Error("unsafe failure", problem)
		}
	}
}

func TestLocalSocketOnly(t *testing.T) {
	file := filepath.Join(t.TempDir(), "local.sock")
	l, e := net.Listen("unix", file)
	if e != nil {
		t.Fatal(e)
	}
	var calls atomic.Int32
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		data, _ := io.ReadAll(r.Body)
		if r.Host != "localhost" || r.Method != "POST" || r.RequestURI != path || string(data) != `{"latE2":1177,"lonE2":-345}` ||
			r.Header.Get("Content-Type") != "application/json" || r.Header.Get("Authorization") != "" ||
			r.Header.Get("Cookie") != "" || r.Header.Get("X-Ridge-Channel") != "" {
			t.Error("unexpected socket request")
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write(encode(sample(28)))
	})}
	go func() { _ = srv.Serve(l) }()
	defer srv.Close()
	cl := clientFor(file)
	defer cl.CloseIdleConnections()
	s := newService(domestic(cl, fixedTime))
	s.now = fixedTime
	w := lookup(routes{"china": s}, "china")
	var out hourly
	if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &out) != nil || out.Issuer != "合成测试台" || out.Issued != sample(28).Issued ||
		out.Expires != sample(28).Expires || calls.Load() != 1 {
		t.Fatal("domestic projection")
	}
	missing := clientFor(filepath.Join(t.TempDir(), "missing.sock"))
	if _, e := domestic(missing, fixedTime)(context.Background(), cell{}); !errors.Is(e, errUpstream) {
		t.Error("missing socket unexpectedly available")
	}
}
