package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestCell(t *testing.T) {
	s := newService(nil)
	s.fetch = func(_ context.Context, c cell) (forecast, error) {
		if c.Lat != 2447 || c.Lon != 11813 {
			t.Error("coordinates lost")
		}
		return forecast{[]byte("{}"), time.Now().Add(time.Minute)}, nil
	}
	for _, v := range []struct {
		req    string
		status int
	}{
		{`{"latE2":2447,"lonE2":11813}`, 200},
		{`{"latE2":100,"lonE2":15,"latE2":0}`, 400}, {`{"latE2":null,"lonE2":15}`, 400}, {`{"latE2":11,"LonE2":15}`, 400}, {`{}`, 400}, {`{"latE2":2447,"lonE2":18101}`, 400}, {`{"latE2":-9024,"lonE2":0}`, 400},
		{`{"latE2":24.47265,"lonE2":0}`, 400},
		{`{"latitude":24.47265,"longitude":0}`, 400},
		{`{"latE2":2447,"lonE2":11813,"history":[1,2,3]}`, 400},
		{`{"latE2":2447,"lonE2":11813}{}`, 400},
		{strings.Repeat(" ", 130) + `{}`, 400}} {
		r := httptest.NewRequest("POST", path, strings.NewReader(v.req))
		r.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		routes{"preview": s}.ServeHTTP(w, r)
		if w.Code != v.status || w.Header().Get("Cache-Control") != "no-store" {
			t.Fatalf("response %d, want %d", w.Code, v.status)
		}
	}
}

func TestRouteGatesAndUnavailable(t *testing.T) {
	h := routes{}
	request := func(method, target string, channels ...string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, target, strings.NewReader(`{"latE2":2447,"lonE2":11813}`))
		r.Header.Set("Content-Type", "application/json")
		for _, channel := range channels {
			r.Header.Add("X-Ridge-Channel", channel)
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	if w := request("GET", path); w.Code != 405 || w.Header().Get("Allow") != "POST" {
		t.Fatal("method gate")
	}
	if w := request("POST", "/wrong"); w.Code != 404 {
		t.Fatal("path gate")
	}
	if w := request("POST", path+"?extra=1"); w.Code != 404 {
		t.Fatal("query gate")
	}
	if w := request("POST", path+"?"); w.Code != 404 {
		t.Fatal("empty query gate")
	}
	for _, channel := range [][]string{{"unknown"}, {"preview", "preview"}} {
		if w := request("POST", path, channel...); w.Code != 400 {
			t.Fatal("channel gate", channel)
		}
	}
	if w := request("POST", path); w.Code != 503 || w.Body.String() != `{"error":"weather_unavailable"}` {
		t.Fatal("missing channel did not fail closed")
	}

	r := httptest.NewRequest("POST", path, strings.NewReader(`{"latE2":0,"lonE2":0}`))
	r.Header.Set("Content-Type", "text/plain")
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 415 {
		t.Fatal("content-type gate")
	}
	r = httptest.NewRequest("POST", path, strings.NewReader(`{"latE2":0,"lonE2":0}`))
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Content-Encoding", "gzip")
	w = httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 415 {
		t.Fatal("content-encoding gate")
	}
}

func TestRouteThrottleAndCancellation(t *testing.T) {
	now := time.Unix(1797249600, 0)
	s := newService(func(context.Context, cell) (forecast, error) {
		return forecast{}, errors.New("must not fetch")
	})
	s.now = func() time.Time { return now }
	for range 15 {
		s.spent = append(s.spent, now)
	}
	r := httptest.NewRequest("POST", path, strings.NewReader(`{"latE2":0,"lonE2":0}`))
	r.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	routes{"preview": s}.ServeHTTP(w, r)
	if w.Code != 429 || w.Header().Get("Retry-After") != "60" {
		t.Fatal("route throttle")
	}
	r = httptest.NewRequest("POST", path, strings.NewReader(`{"latE2":0,"lonE2":0}`))
	r.Header.Set("Content-Type", "application/json")
	cancelled, cancel := context.WithCancel(r.Context())
	cancel()
	w = httptest.NewRecorder()
	routes{"preview": newService(func(context.Context, cell) (forecast, error) {
		t.Error("cancelled request started provider")
		return forecast{}, nil
	})}.ServeHTTP(w, r.WithContext(cancelled))
	if w.Code != 504 {
		t.Fatal("cancelled request status")
	}
}
func TestCache(t *testing.T) {
	s := newService(nil)
	now := time.Unix(1797249600, 0)
	s.now = func() time.Time { return now }
	var calls atomic.Int32
	s.fetch = func(context.Context, cell) (forecast, error) {
		calls.Add(1)
		time.Sleep(2 * time.Millisecond)
		return forecast{[]byte("yes"), now.Add(20 * time.Minute)}, nil
	}
	var wg sync.WaitGroup
	for range 60 {
		wg.Go(func() {
			b, c := s.serve(context.Background(), cell{5, 6})
			if c != 200 || string(b) != "yes" {
				t.Errorf("cache response %d", c)
			}
		})
	}
	wg.Wait()
	if calls.Load() != 1 {
		t.Fatal("duplicate provider lookup")
	}
	now = now.Add(21 * time.Minute)
	s.serve(context.Background(), cell{5, 6})
	if calls.Load() != 2 {
		t.Fatal("stale")
	}
}
func TestThrottle(t *testing.T) {
	s := newService(nil)
	now := time.Unix(1797249600, 0)
	s.now = func() time.Time { return now }
	s.fetch = func(context.Context, cell) (forecast, error) { return forecast{}, errors.New("unavailable") }
	for i := range 15 {
		if b, status := s.serve(context.Background(), cell{i, 0}); status != 503 || b != nil {
			t.Fatal("fallback data")
		}
	}
	if _, c := s.serve(context.Background(), cell{51, 0}); c != 429 {
		t.Fatal("expected limit")
	}
	now = now.Add(time.Minute)
	if _, c := s.serve(context.Background(), cell{51, 0}); c != 503 {
		t.Fatal("limit not lifted")
	}
}
func TestSanitizeAndTime(t *testing.T) {
	now := time.Unix(1797249600, 0)
	times := make([]string, 26)
	for i := range times {
		times[i] = fmt.Sprint(now.Unix() + int64(i)*3600)
	}
	data := map[string]any{"timezone": "Asia/Shanghai", "latitude": 24.4726, "hourly_units": map[string]string{"time": "unixtime", "temperature_2m": "°C", "weather_code": "wmo code", "precipitation_probability": "%", "precipitation": "mm", "wind_speed_10m": "km/h", "wind_direction_10m": "°", "wind_gusts_10m": "km/h", "is_day": ""}}
	values := map[string]any{"time": json.RawMessage("[" + strings.Join(times, ",") + "]")}
	for _, field := range strings.Split(fields, ",") {
		values[field] = make([]float64, len(times))
		if field == "precipitation_probability" {
			values[field] = make([]*float64, len(times))
		}
	}
	data["hourly"] = values
	body, _ := json.Marshal(data)
	clean, err := normalize(body, now, false)
	if err != nil || bytes.Contains(clean.body, []byte("latitude")) || !bytes.Contains(clean.body, []byte("null")) {
		t.Fatal(err)
	}
	if _, err = normalize(body, now.Add(4*time.Hour), false); err == nil {
		t.Fatal("expired")
	}
	values["wind_speed_10m"] = []int{1}
	body, _ = json.Marshal(data)
	if _, err = normalize(body, now, false); err == nil {
		t.Fatal("missing data")
	}
}
