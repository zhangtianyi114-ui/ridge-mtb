package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type fakeSMS struct{ sends, checks atomic.Int32 }

func (s *fakeSMS) send(_ context.Context, phone, flow string) error {
	s.sends.Add(1)
	if phone == "13900000098" {
		return unavailable
	}
	return nil
}
func (s *fakeSMS) check(_ context.Context, phone, flow, code string) error {
	s.checks.Add(1)
	if code == "012345" {
		return nil
	}
	if code == "000000" {
		return unavailable
	}
	return denied
}

func TestSMSProviderContract(t *testing.T) {
	a := newAliyun("synthetic", "synthetic", "")
	phone := "13900000000"
	flow := opaque()
	var body, action string
	calls := 0
	a.client.Transport = roundTripper(func(r *http.Request) (*http.Response, error) {
		calls++
		if r.URL.Host != endpoint || r.Method != "POST" || r.URL.Scheme != "https" || r.Header["x-acs-action"][0] != action {
			t.Fatal("routing")
		}
		q := r.URL.Query()
		if q.Get("CountryCode") != "86" || q.Get("PhoneNumber") != phone || q.Get("OutId") != correlation(flow) {
			t.Fatal("recipient or correlation")
		}
		if action == "SendSmsVerifyCode" {
			want := map[string]string{"CodeLength": "6", "Interval": "60", "ValidTime": "300", "DuplicatePolicy": "1", "TemplateCode": "100001", "SignName": "恒创联众", "TemplateParam": `{"code":"##code##","min":"5"}`, "AutoRetry": "0", "ReturnVerifyCode": "false", "CodeType": "1"}
			for k, v := range want {
				if q.Get(k) != v {
					t.Errorf("wrong %s", k)
				}
			}
		} else if q.Get("VerifyCode") != "012345" {
			t.Fatal("leading zero lost")
		}
		if body == "" {
			return nil, errors.New("do not expose upstream error")
		}
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": {"application/json"}}, Body: io.NopCloser(strings.NewReader(body)), Request: r}, nil
	})
	action = "SendSmsVerifyCode"
	body = `{"Code":"OK","Success":true,"Model":{"BizId":"opaque"}}`
	if e := a.send(t.Context(), phone, flow); e != nil {
		t.Fatal(e)
	}
	body = `{"Code":"OK","Success":true}`
	if e := a.send(t.Context(), phone, flow); e == nil {
		t.Fatal("missing receipt")
	}
	body = ""
	if e := a.send(t.Context(), phone, flow); !errors.Is(e, unavailable) || calls != 3 {
		t.Fatal("must never retry")
	}
	action = "CheckSmsVerifyCode"
	body = `{"Code":"OK","Success":true,"Model":{"VerifyResult":"PASS"}}`
	if e := a.check(t.Context(), phone, flow, "012345"); e != nil {
		t.Fatal(e)
	}
	for _, invalid := range []string{`{"Code":"OK","Success":true,"Model":{"VerifyResult":"UNKNOWN"}}`, `{"Code":"OK","Success":false,"Model":{"VerifyResult":"PASS"}}`, `{}`, `{"Code":"OK","Success":true,"Model":{"VerifyResult":"REJECT"}}`} {
		body = invalid
		if e := a.check(t.Context(), phone, flow, "012345"); e == nil {
			t.Fatal("accepted non-PASS")
		}
	}
}

func TestSMSValidation(t *testing.T) {
	p := &fakeSMS{}
	a := &authAPI{sms: p, slots: make(chan struct{}, 1)}
	check(t, req(a, "GET", sendPath, "", ""), 405, nil)
	check(t, req(a, "POST", sendPath, "", `{"phone":"13800"}`), 400, nil)
	check(t, req(a, "POST", sendPath, "", `{"phone":"13900000000","code":"000000"}`), 400, nil)
	check(t, req(a, "POST", checkPath, "", `{"phone":"13900000000","code":"5000"}`), 400, nil)
	check(t, req(a, "POST", checkPath, "", `{"phone":"13900000000","code":123456}`), 400, nil)
	if p.sends.Load()+p.checks.Load() != 0 {
		t.Fatal("unexpected provider traffic")
	}
}
func TestIsolatedSMS(t *testing.T) {
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("use tests/isolated.sh")
	}
	ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
	defer cancel()
	pool, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	var local bool
	if e := pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth' AND inet_server_addr() IS NULL`).Scan(&local); e != nil || !local {
		t.Fatal("isolated only")
	}
	p := &fakeSMS{}
	newAPI := func() *authAPI {
		return &authAPI{store: store{pool, digest("test secret")}, sms: p, slots: make(chan struct{}, 4)}
	}
	api := newAPI()
	var enabled methods
	check(t, req(api, "GET", optionsPath, "", ""), 200, &enabled)
	if !enabled.SMS || enabled.Fusion {
		t.Fatal("wrong options")
	}
	send := func(phone string, status int) string {
		var response struct {
			FlowID              string
			ExpiresIn, ResendIn int
		}
		w := req(newAPI(), "POST", sendPath, "", fmt.Sprintf(`{"phone":%q}`, phone))
		check(t, w, status, &response)
		if strings.Contains(w.Body.String(), phone) || strings.Contains(w.Body.String(), "012345") {
			t.Fatal("PII in response")
		}
		if status == 200 && (!validOpaque(response.FlowID) || response.ExpiresIn != 300 || response.ResendIn != 60) {
			t.Fatal("invalid challenge")
		}
		return response.FlowID
	}
	verify := func(flow, phone, code string, status int) session {
		var active session
		check(t, req(newAPI(), "POST", checkPath, "", fmt.Sprintf(`{"phone":%q,"code":%q,"flowId":%q}`, phone, code, flow)), status, &active)
		return active
	}
	phone := "13900000001"
	f := send(phone, 200)
	send(phone, 429)
	verify(f, "13900000002", "012345", 401)
	if p.sends.Load() != 1 || p.checks.Load() != 0 {
		t.Fatal("cooldown or phone binding failed")
	}
	verify(f, phone, "000000", 503)
	verify(f, phone, "123456", 401)
	one := verify(f, phone, "012345", 200)
	if one.Account.LastFour != "0001" || one.Token == "" {
		t.Fatal("no account")
	}
	verify(f, phone, "012345", 401)
	check(t, req(api, "GET", mePath, one.Token, ""), 200, nil)
	same, err := api.store.login(ctx, phone)
	if err != nil || same.Account.ID != one.Account.ID || same.Token == one.Token {
		t.Fatal("duplicate account or session")
	}
	check(t, req(api, "POST", logoutPath, one.Token, ""), 204, nil)
	check(t, req(api, "GET", mePath, one.Token, ""), 401, nil)
	phone = "13900000003"
	f = send(phone, 200)
	for i := 0; i < 5; i++ {
		verify(f, phone, "999999", 401)
	}
	before := p.checks.Load()
	verify(f, phone, "012345", 401)
	if p.checks.Load() != before {
		t.Fatal("attempt cap")
	}
	send("13900000098", 503)
	send("13900000098", 429)
	var count int
	err = pool.QueryRow(ctx, "SELECT issued FROM auth.sms_budget").Scan(&count)
	if err != nil || count != 3 {
		t.Fatalf("unexpected spent %d", count)
	}
	if _, e := pool.Exec(ctx, "UPDATE auth.sms_budget SET issued=0"); e == nil {
		t.Fatal("reset allowed")
	}
	if _, e := pool.Exec(ctx, "UPDATE auth.sms_budget SET cap=49"); e == nil {
		t.Fatal("budget editable")
	}
	if _, e := pool.Exec(ctx, "SELECT auth.prune_expired()"); e != nil {
		t.Fatal(e)
	}
	var wg sync.WaitGroup
	var passed atomic.Int32
	for i := 0; i < 80; i++ {
		wg.Go(func() {
			e := api.store.reserveSMS(ctx, fmt.Sprintf("13900001%03d", i), fmt.Sprintf("192.0.2.%d", i+1), opaque())
			if e == nil {
				passed.Add(1)
			} else if !errors.Is(e, full) {
				t.Error(e)
			}
		})
	}
	wg.Wait()
	if passed.Load() != 47 {
		t.Fatalf("allowed %d more requests", passed.Load())
	}
	check(t, req(newAPI(), "GET", optionsPath, "", ""), 200, &enabled)
	if enabled.SMS {
		t.Fatal("closed SMS advertised")
	}
	send("13900000007", 503)
	if p.sends.Load() != 3 {
		t.Fatal("provider reached after cap")
	}
}
