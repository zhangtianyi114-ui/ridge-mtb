//go:build ridgelab

package main

import (
	"encoding/hex"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestLabIsolation(t *testing.T) {
	code := strings.Repeat("B", 24)
	line := "1001 " + hex.EncodeToString(digest(code))
	for _, bad := range []string{"", line + "\n" + line, "1001 " + code, "1000 " + line, "1001 00"} {
		if _, err := parseInvites(bad); err == nil {
			t.Fatal("accepted malformed invitations")
		}
	}
	invites, err := parseInvites(line)
	if err != nil {
		t.Fatal(err)
	}
	path := t.TempDir() + "/preview.apk"
	if err = os.WriteFile(path, []byte("demo"), 0600); err != nil {
		t.Fatal(err)
	}
	server := &labServer{&authAPI{slots: make(chan struct{}, 2)}, invites, digest("example"), path}
	check := func(method, path, body string, want int) {
		t.Helper()
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
		r.Header.Set("X-Ridge-Peer", "192.0.2.1")
		w := httptest.NewRecorder()
		server.ServeHTTP(w, r)
		if w.Code != want || w.Header().Get("Cache-Control") != "private, no-store" || strings.Contains(w.Body.String(), code) {
			t.Fatalf("%s returned %d, expected %d", path, w.Code, want)
		}
	}
	for _, p := range []string{startPath, sendPath, verifyPath, checkPath, clubPath, closeAccountPath, submissionPath, photoPath, profilePath, teamsPath, pulsePath, configPrefix + "play"} {
		check("POST", p, "{}", 404)
	}
	check("GET", labLogin, "", 405)
	check("POST", labLogin+"?code=test", "{}", 400)
	check("POST", labLogin, `{"code":"bad","phone":"invalid"}`, 400)
	for i := 0; i < 5; i++ {
		check("POST", labLogin, `{"code":"bad"}`, 401)
	}
	check("POST", labLogin, `{"code":"bad"}`, 429)
	check("GET", "/install/unknown", "", 404)
	check("GET", "/install/example", "", 200)
	expired := time.Now().Add(-8 * 24 * time.Hour)
	if err = os.Chtimes(path, expired, expired); err != nil {
		t.Fatal(err)
	}
	check("GET", "/install/example", "", 404)
}
