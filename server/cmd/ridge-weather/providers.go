package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const (
	previewEndpoint  = "https://api.open-meteo.com/v1/forecast"
	customerEndpoint = "https://customer-api.open-meteo.com/v1/forecast"
	chinaSocket      = "/run/ridge-cn-weather/forecast.sock"
	credentialName   = "open-meteo-api-key"
	fields           = "temperature_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_direction_10m,wind_gusts_10m,is_day"
	maxResponse      = 32768
)

var (
	errConfiguration = errors.New("invalid provider configuration")
	errUpstream      = errors.New("forecast unavailable")
)

// Private and licensed modes are mutually exclusive. In licensed mode even
// a missing or explicitly preview header cannot select the public API.
func configure(mode, china, play, credentials string) (routes, error) {
	switch mode {
	case "private-preview":
		if china != "" || play != "" {
			return nil, errConfiguration
		}
		return routes{"preview": newService(openMeteo(clientFor(""), "", time.Now))}, nil
	case "licensed":
		if china != "" && china != "local-licensed" || play != "" && play != "open-meteo-customer" || china == "" && play == "" {
			return nil, errConfiguration
		}
		channels := routes{}
		if china != "" {
			channels["china"] = newService(domestic(clientFor(chinaSocket), time.Now))
		}
		if play != "" {
			key, err := loadKey(credentials)
			if err != nil {
				return nil, errConfiguration
			}
			channels["play"] = newService(openMeteo(clientFor(""), key, time.Now))
		}
		return channels, nil
	default:
		return nil, errConfiguration
	}
}

func loadKey(dir string) (string, error) {
	if !filepath.IsAbs(dir) {
		return "", errConfiguration
	}
	filename := filepath.Join(dir, credentialName)
	info, err := os.Lstat(filename)
	if err != nil {
		return "", errConfiguration
	}
	// systemd may expose a named-user read ACL through the group mode bits
	// (0440) while keeping the credential directory private to this unit.
	// Accept the documented systemd forms and reject writable or world-readable
	// files. The credential directory and ACL are managed by systemd.
	mode := info.Mode().Perm()
	if !info.Mode().IsRegular() || mode != 0400 && mode != 0440 || info.Size() > 258 {
		return "", errConfiguration
	}
	raw, err := os.ReadFile(filename)
	if err != nil {
		return "", errConfiguration
	}
	key := strings.TrimSuffix(strings.TrimSuffix(string(raw), "\n"), "\r")
	if len(key) == 0 || len(key) > 256 {
		return "", errConfiguration
	}
	for _, ch := range key {
		if ch > 126 || ch < 33 {
			return "", errConfiguration
		}
	}
	return key, nil
}

// No system proxy, redirects, externally supplied hosts, or inherited client
// headers. A domestic request can only dial the local Unix socket.
func clientFor(socket string) *http.Client {
	dialer := &net.Dialer{Timeout: 2500 * time.Millisecond}
	t := &http.Transport{
		DialContext: dialer.DialContext, TLSHandshakeTimeout: 3 * time.Second,
		ResponseHeaderTimeout: 6 * time.Second, MaxResponseHeaderBytes: 16384,
		MaxIdleConnsPerHost: 4, IdleConnTimeout: 45 * time.Second,
	}
	if socket != "" {
		t.DialContext = func(ctx context.Context, _, _ string) (net.Conn, error) {
			return dialer.DialContext(ctx, "unix", socket)
		}
	}
	return &http.Client{Transport: t, Timeout: lookupTimeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
}

func openMeteo(client *http.Client, key string, now func() time.Time) fetcher {
	return func(ctx context.Context, c cell) (forecast, error) {
		q := url.Values{"latitude": {fmt.Sprintf("%.2f", float64(c.Lat)/100)}, "longitude": {fmt.Sprintf("%.2f", float64(c.Lon)/100)},
			"hourly": {fields}, "timeformat": {"unixtime"}, "timezone": {"auto"}, "forecast_hours": {"28"},
			"wind_speed_unit": {"kmh"}, "temperature_unit": {"celsius"}, "precipitation_unit": {"mm"}}
		endpoint := previewEndpoint
		if key != "" {
			endpoint = customerEndpoint
			q.Set("apikey", key)
		}
		req, err := http.NewRequestWithContext(ctx, "GET", endpoint+"?"+q.Encode(), nil)
		if err != nil {
			return forecast{}, errUpstream
		}
		return retrieve(client, req, now, false)
	}
}
func domestic(client *http.Client, now func() time.Time) fetcher {
	return func(ctx context.Context, c cell) (forecast, error) {
		body, _ := json.Marshal(c)
		req, err := http.NewRequestWithContext(ctx, "POST", "http://localhost"+path, bytes.NewReader(body))
		if err != nil {
			return forecast{}, errUpstream
		}
		req.Header.Set("Content-Type", "application/json")
		return retrieve(client, req, now, true)
	}
}
func retrieve(client *http.Client, req *http.Request, now func() time.Time, china bool) (forecast, error) {
	req.Header.Set("User-Agent", "RIDGE-MTB/0.8")
	req.Header.Set("Accept", "application/json")
	res, err := client.Do(req)
	if err != nil {
		// net/url.Error includes coordinates and the commercial key. Never wrap it,
		// send upstream diagnostics to the rider, or write raw errors to logs.
		if errors.Is(err, context.DeadlineExceeded) {
			return forecast{}, context.DeadlineExceeded
		}
		return forecast{}, errUpstream
	}
	defer res.Body.Close()
	typ, _, err := mime.ParseMediaType(res.Header.Get("Content-Type"))
	if res.StatusCode != 200 || err != nil || typ != "application/json" || res.ContentLength > maxResponse {
		return forecast{}, errUpstream
	}
	data, err := io.ReadAll(io.LimitReader(res.Body, maxResponse+1))
	if err != nil || len(data) > maxResponse {
		return forecast{}, errUpstream
	}
	return normalize(data, now(), china)
}
