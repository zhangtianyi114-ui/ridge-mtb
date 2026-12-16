package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"regexp"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// Opt in on a disposable emulator. TLS, tokens, sessions and database are test-local.
// The release and debug apps never include a test login route or a test CA.
func TestAndroidLoopback(t *testing.T) {
	serial := os.Getenv("RIDGE_ANDROID_TEST_SERIAL")
	if serial == "" {
		t.Skip("use RIDGE_ANDROID_TEST_SERIAL with a disposable emulator")
	}
	if !regexp.MustCompile("^emulator-[0-9]+$").MatchString(serial) {
		t.Fatal("disposable emulator required")
	}
	ctx, cancel := context.WithTimeout(t.Context(), 180*time.Second)
	defer cancel()
	adb := func(args ...string) string {
		t.Helper()
		b, e := exec.CommandContext(ctx, "adb", append([]string{"-s", serial}, args...)...).CombinedOutput()
		if e != nil {
			t.Fatalf("emulator command: %s", e)
		}
		return strings.TrimSpace(string(b))
	}
	if adb("shell", "getprop", "ro.kernel.qemu") != "1" {
		t.Fatal("requires an emulator")
	}
	dsn := os.Getenv("RIDGE_ANDROID_TEST_DSN")
	if dsn == "" {
		t.Fatal("use tests/docker.sh")
	}
	db, e := openDatabase(ctx, dsn)
	if e != nil {
		t.Fatal(e)
	}
	defer db.Close()
	var isolated bool
	if db.QueryRow(ctx, "SELECT current_database()='ridge_android' AND current_user='ridge_auth' AND inet_server_addr() IS NULL").Scan(&isolated) != nil || !isolated {
		t.Fatal("requires isolated Unix socket")
	}
	a := &authAPI{store: store{db, digest("android-only")}, slots: make(chan struct{}, 4)}
	first, e := a.store.login(ctx, "13900009701")
	if e != nil {
		t.Fatal(e)
	}
	second, e := a.store.login(ctx, "13900009702")
	if e != nil {
		t.Fatal(e)
	}
	if adb("shell", "settings", "get", "global", "wifi_on") != "1" || adb("shell", "settings", "get", "global", "mobile_data") != "1" {
		t.Fatal("test emulator needs Wi-Fi and data on")
	}
	restore := func() {
		for _, key := range []string{"data", "wifi"} {
			_ = exec.Command("adb", "-s", serial, "shell", "svc", key, "enable").Run()
		}
	}
	defer restore()
	var attempts atomic.Int32
	var reconnected atomic.Bool
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/test/reconnect" {
			if attempts.Load() != 0 {
				t.Error("upload attempted offline")
			}
			reconnected.Store(true)
			restore()
			w.WriteHeader(204)
			return
		}
		r.Header.Set("X-Ridge-Peer", "192.0.2.10")
		if r.URL.Path == reportPath && attempts.Add(1) == 1 {
			problem(w, 503, "retry")
			return
		}
		a.ServeHTTP(w, r)
	}))
	defer srv.Close()
	port := srv.Listener.Addr().(*net.TCPAddr).Port
	adb("reverse", "--no-rebind", "tcp:19463", "tcp:"+strconv.Itoa(port))
	defer exec.Command("adb", "-s", serial, "reverse", "--remove", "tcp:19463").Run()
	data, _ := json.Marshal(map[string]any{"cert": srv.Certificate().Raw, "first": first, "second": second})
	adb("shell", "svc", "wifi", "disable")
	adb("shell", "svc", "data", "disable")
	out := adb("shell", "am", "instrument", "-w", "-e", "fixture", base64.RawURLEncoding.EncodeToString(data), "-e", "class", "cn.ridge.mtb.RideLoopbackTest", "cn.ridge.mtb.lab.test/androidx.test.runner.AndroidJUnitRunner")
	if !strings.Contains(out, "OK (1 test)") || attempts.Load() < 2 || !reconnected.Load() {
		t.Fatalf("instrumentation failed, %d requests\n%s", attempts.Load(), out)
	}
	t.Log("emulator upload, transient retry, restore, deletion, account isolation and community verified")
}
