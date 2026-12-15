package main

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"time"

	openapi "github.com/alibabacloud-go/darabonba-openapi/v2/utils"
	pn "github.com/alibabacloud-go/dypnsapi-20170525/v4/client"
	"github.com/alibabacloud-go/tea/dara"
)

const (
	schemeCode  = "FA000000009859002056"
	packageName = "cn.ridge.mtb"
	packageSign = "48669d01c387eff1474ce3709a31e479"
	endpoint    = "dypnsapi.aliyuncs.com"
)

var unavailable = errors.New("identity service unavailable")

type provider interface {
	issue(context.Context) (string, error)
	verify(context.Context, string) (string, error)
}

type aliyun struct {
	id, secret, sts string
	client          *http.Client
}

func newAliyun(id, secret, sts string) *aliyun {
	return &aliyun{id, secret, sts, &http.Client{Timeout: 7 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
}

type sdkTransport struct {
	ctx    context.Context
	client *http.Client
}

func (t sdkTransport) Call(r *http.Request, _ *http.Transport) (*http.Response, error) {
	if r.URL.Scheme != "https" || r.URL.Host != endpoint || r.Method != "POST" {
		return nil, unavailable
	}
	return t.client.Do(r.WithContext(t.ctx))
}
func (a *aliyun) sdk(ctx context.Context) (*pn.Client, error) {
	cfg := &openapi.Config{AccessKeyId: &a.id, AccessKeySecret: &a.secret, Endpoint: dara.String(endpoint),
		HttpClient: sdkTransport{ctx, a.client}}
	if a.sts != "" {
		cfg.SecurityToken = &a.sts
	}
	return pn.NewClient(cfg)
}
func options() *dara.RuntimeOptions {
	return &dara.RuntimeOptions{Autoretry: dara.Bool(false), MaxAttempts: dara.Int(1), ConnectTimeout: dara.Int(2000), ReadTimeout: dara.Int(5000)}
}
func (a *aliyun) issue(ctx context.Context) (string, error) {
	client, err := a.sdk(ctx)
	if err != nil {
		return "", unavailable
	}
	resp, err := client.GetFusionAuthTokenWithOptions(&pn.GetFusionAuthTokenRequest{
		PackageName: dara.String(packageName), PackageSign: dara.String(packageSign),
		Platform: dara.String("Android"), SchemeCode: dara.String(schemeCode),
		DurationSeconds: dara.Int64(900)}, options())
	if err != nil || resp == nil || resp.Body == nil || !dara.BoolValue(resp.Body.Success) ||
		dara.StringValue(resp.Body.Code) != "OK" || dara.StringValue(resp.Body.Model) == "" {
		return "", unavailable
	}
	return *resp.Body.Model, nil
}
func (a *aliyun) verify(ctx context.Context, proof string) (string, error) {
	client, err := a.sdk(ctx)
	if err != nil {
		return "", unavailable
	}
	resp, err := client.VerifyWithFusionAuthTokenWithOptions(&pn.VerifyWithFusionAuthTokenRequest{VerifyToken: &proof}, options())
	if err != nil || resp == nil || resp.Body == nil {
		return "", unavailable
	}
	body := resp.Body
	if !dara.BoolValue(body.Success) || dara.StringValue(body.Code) != "OK" || body.Model == nil ||
		dara.StringValue(body.Model.VerifyResult) != "PASS" {
		return "", denied
	}
	return normalize(dara.StringValue(body.Model.PhoneNumber))
}

// Alibaba generates the code, verifies it and invalidates older codes.
// Never request a copy of a code or put a phone number into the correlation ID.
func (a *aliyun) send(ctx context.Context, phone, flow string) error {
	client, err := a.sdk(ctx)
	if err != nil {
		return unavailable
	}
	resp, err := client.SendSmsVerifyCodeWithOptions(&pn.SendSmsVerifyCodeRequest{
		PhoneNumber: &phone, CountryCode: dara.String("86"),
		SignName: dara.String("恒创联众"), TemplateCode: dara.String("100001"),
		TemplateParam: dara.String(`{"code":"##code##","min":"5"}`),
		ValidTime:     dara.Int64(300), Interval: dara.Int64(60),
		DuplicatePolicy: dara.Int64(1), CodeLength: dara.Int64(6), CodeType: dara.Int64(1),
		ReturnVerifyCode: dara.Bool(false), AutoRetry: dara.Int64(0), OutId: dara.String(correlation(flow)),
	}, options())
	if err != nil || resp == nil || resp.Body == nil {
		return unavailable
	}
	b := resp.Body
	if dara.StringValue(b.Code) == "isv.BUSINESS_LIMIT_CONTROL" {
		return throttled
	}
	if !dara.BoolValue(b.Success) || dara.StringValue(b.Code) != "OK" || b.Model == nil || dara.StringValue(b.Model.BizId) == "" {
		return unavailable
	}
	return nil
}
func correlation(flow string) string { return fmt.Sprintf("%x", digest(flow)[:16]) }
func (a *aliyun) check(ctx context.Context, phone, flow, code string) error {
	client, err := a.sdk(ctx)
	if err != nil {
		return unavailable
	}
	resp, err := client.CheckSmsVerifyCodeWithOptions(&pn.CheckSmsVerifyCodeRequest{
		PhoneNumber: &phone, CountryCode: dara.String("86"), VerifyCode: &code, OutId: dara.String(correlation(flow)),
	}, options())
	if err != nil || resp == nil || resp.Body == nil {
		return unavailable
	}
	b := resp.Body
	if !dara.BoolValue(b.Success) || dara.StringValue(b.Code) != "OK" || b.Model == nil || dara.StringValue(b.Model.VerifyResult) != "PASS" {
		return denied
	}
	return nil
}
