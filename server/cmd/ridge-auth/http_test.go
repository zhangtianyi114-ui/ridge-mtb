package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http/httptest"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type fakeProvider struct{ issued, verified atomic.Int32 }

func (p *fakeProvider) issue(context.Context) (string, error) {
	p.issued.Add(1)
	return "sdk-opaque", nil
}
func (p *fakeProvider) verify(_ context.Context, proof string) (string, error) {
	p.verified.Add(1)
	if proof == "fail" {
		return "", denied
	}
	if proof == "down" {
		return "", errors.New("private error")
	}
	return "+8613800001234", nil
}
func req(api *authAPI, method, path, token, body string) *httptest.ResponseRecorder {
	w := httptest.NewRecorder()
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	r.Header.Set("X-Ridge-Peer", "192.0.2.10")
	if body != "" {
		r.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	api.ServeHTTP(w, r)
	return w
}
func check(t *testing.T, w *httptest.ResponseRecorder, status int, dst any) {
	t.Helper()
	if w.Code != status || !strings.Contains(w.Header().Get("Cache-Control"), "no-store") {
		t.Fatalf("status=%d, expected %d, response=%s", w.Code, status, w.Body)
	}
	for _, s := range []string{"13800001234", "private error", "phone_key", "proof_digest"} {
		if strings.Contains(w.Body.String(), s) {
			t.Fatal("unredacted response")
		}
	}
	if dst != nil {
		if err := json.Unmarshal(w.Body.Bytes(), dst); err != nil {
			t.Fatal(err)
		}
	}
}
func TestInput(t *testing.T) {
	for _, s := range []string{"13800001234", "+8613800001234", "8613800001234"} {
		if v, e := normalize(s); v != "13800001234" || e != nil {
			t.Fatal("canonical form")
		}
	}
	for _, s := range []string{"", "+1", "138****1234", "23800001234", "13800001234 ", "0013800001234", "13800001234\n"} {
		if _, e := normalize(s); e == nil {
			t.Fatal("invalid number accepted")
		}
	}
	if !validOpaque(opaque()) || validOpaque("a") || validOpaque(strings.Repeat("!", 43)) || validProof("foo\n") || validProof("") {
		t.Fatal("invalid token format check")
	}
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "GET", startPath, "", ""), 405, nil)
	check(t, req(a, "GET", mePath+"?token=x", "", ""), 400, nil)
	check(t, req(a, "GET", mePath, "", ""), 401, nil)
	check(t, req(a, "POST", logoutPath, "bad", ""), 401, nil)
	check(t, req(a, "POST", startPath, "", "{}"), 400, nil)
	check(t, req(a, "POST", verifyPath, "", ""), 415, nil)
	check(t, req(a, "POST", verifyPath, "", `{"flowId":"`+opaque()+`","verifyToken":"proof","phone":"13800001234"}`), 400, nil)
	check(t, req(a, "POST", verifyPath, "", `{"flowId":"`+opaque()+`","verifyToken":"proof"}{}`), 400, nil)
	check(t, req(a, "POST", verifyPath, "", strings.Repeat(" ", 17000)+"{}"), 400, nil)
	check(t, req(a, "GET", "/v1/trails", "", ""), 404, nil)
}
func TestLimits(t *testing.T) {
	l := limiter{}
	now := time.Now()
	for i := 0; i < 3; i++ {
		if !l.allowed("2001:db8::1", startPath, now) {
			t.Fatal("throttled early")
		}
	}
	if l.allowed("2001:db8::2", startPath, now) || !l.allowed("2001:db8::1", mePath, now) || !l.allowed("2001:db8::1", startPath, now.Add(time.Minute)) || l.allowed("", startPath, now) {
		t.Fatal("limit rules")
	}
}

func TestIsolatedAuth(t *testing.T) {
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("use tests/isolated.sh")
	}
	ctx := t.Context()
	pool, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	var safe bool
	if err = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth' AND inet_server_addr() IS NULL`).Scan(&safe); err != nil || !safe {
		t.Fatal("requires isolated test cluster")
	}
	p := &fakeProvider{}
	a := &authAPI{store: store{pool, digest("test secret")}, provider: p, slots: make(chan struct{}, 12)}
	check(t, req(a, "GET", "/readyz", "", ""), 200, nil)
	var ok bool
	if err = pool.QueryRow(ctx, `SELECT NOT has_schema_privilege('ridge_api','auth','USAGE') AND
 NOT has_table_privilege('ridge_api','auth.accounts','SELECT') AND
 NOT has_column_privilege('ridge_auth','auth.preview','cap','UPDATE') AND
 NOT has_table_privilege('ridge_auth','auth.accounts','DELETE')`).Scan(&ok); err != nil || !ok {
		t.Fatal("unexpected grants")
	}
	login := func(proof string) session {
		t.Helper()
		var start struct{ FlowID, AuthToken string }
		check(t, req(a, "POST", startPath, "", ""), 200, &start)
		if !validOpaque(start.FlowID) || start.AuthToken != "sdk-opaque" {
			t.Fatal("bad flow")
		}
		b := fmt.Sprintf(`{"flowId":%q,"verifyToken":%q}`, start.FlowID, proof)
		var active session
		check(t, req(a, "POST", verifyPath, "", b), 200, &active)
		check(t, req(a, "POST", verifyPath, "", b), 401, nil)
		if !validOpaque(active.Token) || active.Account.ID == "" || active.Account.LastFour != "1234" || time.Until(active.Account.ExpiresAt) < 29*24*time.Hour {
			t.Fatal("bad login response")
		}
		return active
	}
	first := login("alpha")
	second := login("beta")
	if first.Token == second.Token || first.Account.ID != second.Account.ID || p.verified.Load() != 2 {
		t.Fatal("account/session isolation")
	}
	var profile account
	check(t, req(a, "GET", mePath, first.Token, ""), 200, &profile)
	if profile.ID != first.Account.ID {
		t.Fatal("wrong account")
	}
	check(t, req(a, "POST", logoutPath, first.Token, ""), 204, nil)
	check(t, req(a, "POST", logoutPath, first.Token, ""), 204, nil)
	check(t, req(a, "GET", mePath, first.Token, ""), 401, nil)
	check(t, req(a, "GET", mePath, second.Token, ""), 200, nil)
	var begin struct{ FlowID string }
	check(t, req(a, "POST", startPath, "", ""), 200, &begin)
	check(t, req(a, "POST", startPath, "", ""), 429, nil)
	if err := a.store.consume(ctx, begin.FlowID, "alpha"); !errors.Is(err, denied) {
		t.Fatalf("proof reused: %v", err)
	}
	check(t, req(a, "POST", verifyPath, "", fmt.Sprintf(`{"flowId":%q,"verifyToken":"down"}`, begin.FlowID)), 503, nil)
	if p.issued.Load() != 3 || p.verified.Load() != 3 {
		t.Fatal("unexpected provider calls")
	}
	var wins, slots atomic.Int32
	flow := opaque()
	if err := a.store.reserve(ctx, flow); err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	for i := 0; i < 32; i++ {
		wg.Go(func() {
			if err := a.store.consume(ctx, flow, opaque()); err == nil {
				wins.Add(1)
			} else if !errors.Is(err, denied) {
				t.Error(err)
			}
			if err := a.store.reserve(ctx, opaque()); err == nil {
				slots.Add(1)
			} else if !errors.Is(err, full) {
				t.Error(err)
			}
		})
	}
	wg.Wait()
	if wins.Load() != 1 || slots.Load() != 16 {
		t.Fatalf("flow consumed %d times, reservations %d", wins.Load(), slots.Load())
	}
	a.limiter = limiter{}
	check(t, req(a, "POST", startPath, "", ""), 503, nil)
	if p.issued.Load() != 3 {
		t.Fatal("provider reached after cap")
	}
	var count int
	err = pool.QueryRow(ctx, `SELECT count(*) FROM auth.accounts WHERE last_four='1234' AND octet_length(phone_key)=32`).Scan(&count)
	if err != nil || count != 1 {
		t.Fatal("unexpected account persistence")
	}
}
