package main

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"
)

type roundTripper func(*http.Request) (*http.Response, error)

func (f roundTripper) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestProviderContract(t *testing.T) {
	// Exercise the real SDK's encoding and response decoding without reaching Alibaba.
	a := newAliyun("synthetic", "synthetic", "")
	ctx, cancel := context.WithTimeout(t.Context(), time.Second)
	defer cancel()
	var action, body string
	count := 0
	a.client.Transport = roundTripper(func(r *http.Request) (*http.Response, error) {
		count++
		if r.URL.Host != endpoint || r.URL.Scheme != "https" || r.Method != "POST" || r.Context().Err() != nil {
			t.Fatal("bad provider transport")
		}
		if headers := r.Header["x-acs-action"]; len(headers) != 1 || headers[0] != action {
			t.Fatal("unexpected SDK action")
		}
		q := r.URL.Query()
		if action == "GetFusionAuthToken" {
			if q.Get("Platform") != "Android" || q.Get("SchemeCode") != schemeCode || q.Get("PackageSign") != packageSign || q.Get("PackageName") != packageName || q.Get("DurationSeconds") != "900" {
				t.Fatal("invalid preview binding")
			}
		} else if q.Get("VerifyToken") != "proof/+==" {
			t.Fatal("invalid proof")
		}
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": {"application/json"}}, Body: io.NopCloser(strings.NewReader(body)), Request: r}, nil
	})
	action = "GetFusionAuthToken"
	body = `{"Success":true,"Code":"OK","Model":"short-lived"}`
	if result, err := a.issue(ctx); err != nil || result != "short-lived" {
		t.Fatalf("SDK issue failed: %v", err)
	}
	for _, b := range []string{`{"Success":false,"Code":"OK","Model":"ignore"}`, `{"Success":true,"Code":"ERROR","Model":"ignore"}`, `{"Success":true,"Code":"OK"}`} {
		body = b
		if _, err := a.issue(ctx); !errors.Is(err, unavailable) {
			t.Fatal("invalid issue accepted")
		}
	}
	action = "VerifyWithFusionAuthToken"
	body = `{"Success":true,"Code":"OK","Model":{"PhoneNumber":"13800001234","VerifyResult":"PASS"}}`
	if phone, err := a.verify(ctx, "proof/+=="); err != nil || phone != "13800001234" {
		t.Fatalf("SDK result failed: %v", err)
	}
	for _, b := range []string{
		`{}`, `{"Success":true,"Code":"OK"}`,
		`{"Success":false,"Code":"OK","Model":{"PhoneNumber":"13800001234","VerifyResult":"PASS"}}`,
		`{"Success":true,"Code":"OK","Model":{"PhoneNumber":"13800001234","VerifyResult":"UNKNOWN"}}`,
		`{"Success":true,"Code":"OK","Model":{"PhoneNumber":"138****1234","VerifyResult":"PASS"}}`,
		`{"Success":true,"Code":"ERROR","Model":{"PhoneNumber":"13800001234","VerifyResult":"PASS"}}`,
	} {
		body = b
		if phone, err := a.verify(ctx, "proof/+=="); !errors.Is(err, denied) || phone != "" {
			t.Fatal("non-PASS or incomplete proof accepted")
		}
	}
	if count != 11 {
		t.Fatalf("unexpected provider requests: %d", count)
	}
	count = 0
	a.client.Transport = roundTripper(func(*http.Request) (*http.Response, error) { count++; return nil, errors.New("private provider error") })
	if _, err := a.verify(ctx, "proof/+=="); err != unavailable || count != 1 {
		t.Errorf("provider errors must be redacted and not retried: count=%d", count)
	}
}
