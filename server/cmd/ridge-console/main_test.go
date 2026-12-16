package main

import (
	"bytes"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
	"ridge/internal/rollout"
)

func consoleRequest(a *server, method, path, token string, body []byte) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, "http://127.0.0.1:9991"+path, bytes.NewReader(body))
	r.Header.Set("Origin", "http://127.0.0.1:9991")
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	if len(body) > 0 {
		r.Header.Set("Content-Type", "application/json")
	}
	w := httptest.NewRecorder()
	a.ServeHTTP(w, r)
	return w
}

func TestConsoleLocalOnly(t *testing.T) {
	key := make([]byte, 32)
	rand.Read(key)
	a := &server{key: key}
	for _, link := range []string{"/", "/app.js", "/style.css"} {
		w := consoleRequest(a, "GET", link, "", nil)
		if w.Code != 200 || w.Body.Len() < 100 || w.Header().Get("Cache-Control") != "no-store" || !strings.Contains(w.Header().Get("Content-Security-Policy"), "default-src 'none'") {
			t.Fatal("missing static asset or header", link)
		}
	}
	now := time.Now()
	if !valid(key, issue(key, now), now) {
		t.Fatal("fresh login")
	}
	for _, v := range []string{"", issue(key, now.Add(-lifetime)), issue(key, now.Add(time.Minute)), issue(key, now) + "x"} {
		if w := consoleRequest(a, "GET", "/admin/overview", v, nil); w.Code != 401 {
			t.Fatal(w.Code)
		}
	}
	for _, link := range []string{"/admin/overview?offset=0", "/admin/reports?offset=-1", "/admin/reports?offset=0&offset=0", "/admin/reports?offset=010", "/admin/reports?offset=1000000000", "/admin/config?unknown"} {
		if consoleRequest(a, "GET", link, "", nil).Code != 400 {
			t.Fatal(link)
		}
	}
	for _, host := range []string{"untrusted.invalid", "localhost:1234"} {
		r := httptest.NewRequest("GET", "http://"+host+"/", nil)
		r.Header.Set("Origin", "http://untrusted.invalid")
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		if w.Code != 403 {
			t.Fatal("non-local origin", host)
		}
	}
	if consoleRequest(a, "POST", "/admin/config", issue(key, now), []byte(`{"channel":"china","channel":"play"}`)).Code != 400 {
		t.Fatal("duplicate key")
	}
}

func TestStrictRelease(t *testing.T) {
	const input = `{"channel":"china","revision":4,"ttlSeconds":3600,"notice":"更新","features":{"publishing":true,"teamCreation":true,"cloudBackup":false,"weather":true},"update":{"code":18,"name":"0.8.1","minimum":0,"url":"https://appgallery.huawei.com/app/C891","notes":"修复"}}`
	good, ok := parseConfig([]byte(input))
	if !ok || good.Channel != "china" {
		t.Fatal("valid release")
	}
	for _, bad := range [][2]string{
		{`"notice":"更新",`, ""}, {`"cloudBackup":false,`, ""}, {`"cloudBackup":false`, `"cloudBackup":null`},
		{`"publishing":true`, `"publishing":true,"publishing":false`}, {`"teamCreation":true`, `"teamCreation":true,"other":true`},
		{"0.8.1", "0.8a"}, {"0.8.1", "00.8.1"}, {"https://appgallery.huawei.com", "https://example.org"},
		{"C891", "C891?link=1"}, {"3600", "30"}, {`"minimum":0`, `"minimum":19`}, {"更新", strings.Repeat("新", 161)}, {"更新", `\u202e`},
	} {
		if _, ok := parseConfig([]byte(strings.Replace(input, bad[0], bad[1], 1))); ok {
			t.Fatal("accepted invalid payload", bad[0])
		}
	}
}

func TestConsoleStorage(t *testing.T) {
	ctx := t.Context()
	if os.Getenv("RIDGE_CONSOLE_TEST_DSN") == "" {
		t.Skip("isolated dashboard only")
	}
	connect := func(dsn, role string) *pgxpool.Pool {
		db, err := pgxpool.New(ctx, dsn)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(db.Close)
		var ok bool
		if e := db.QueryRow(ctx, `SELECT current_database()='ridge_dashboard' AND inet_server_addr() IS NULL AND (current_user=$1 OR $1='')`, role).Scan(&ok); e != nil || !ok {
			t.Fatal("needs local dashboard database", e)
		}
		return db
	}
	dsn := os.Getenv("RIDGE_DASH_TEST_DSN")
	db := connect(os.Getenv("RIDGE_CONSOLE_TEST_DSN"), "ridge_console")
	admin := connect(dsn, "")
	auth := connect(dsn+" options='-c role=ridge_auth'", "ridge_auth")
	key := make([]byte, 32)
	rand.Read(key)
	a := &server{db, key, t.TempDir()}
	token := issue(key, time.Now())
	call := func(method, path string, body any, status int, result any) *httptest.ResponseRecorder {
		t.Helper()
		var data []byte
		if body != nil {
			var e error
			data, e = json.Marshal(body)
			if e != nil {
				t.Fatal(e)
			}
		}
		w := consoleRequest(a, method, path, token, data)
		if w.Code != status {
			t.Fatalf("%s %s returned %d wanted %d: %.160s", method, path, w.Code, status, w.Body.String())
		}
		if result != nil {
			if err := json.Unmarshal(w.Body.Bytes(), result); err != nil {
				t.Fatal(err)
			}
		}
		return w
	}
	for _, query := range []string{"SELECT * FROM auth.accounts", "SELECT * FROM auth.sessions", "SELECT * FROM ops.activity", "SELECT * FROM ops.visits", "SELECT * FROM rides_private.tracks", "SELECT * FROM club.messages", "UPDATE ops.releases SET code=4"} {
		if _, e := db.Exec(ctx, query); e == nil {
			t.Fatal("unexpected console grant", query)
		}
	}
	if _, e := auth.Exec(ctx, "SELECT * FROM ops.review_queue"); e == nil {
		t.Fatal("unexpected mobile role grant")
	}
	var configs struct{ Current, History []rollout.Config }
	call("GET", "/admin/config", nil, 200, &configs)
	if len(configs.Current) != 3 || len(configs.History) != 0 {
		t.Fatal("seeding")
	}
	for _, current := range configs.Current {
		change := current
		change.Notice = "明天晨骑"
		change.Features.Publishing = false
		change.Update = rollout.Update{Code: 18, Name: "0.8.1", Minimum: 17, Notes: "更新示例"}
		switch change.Channel {
		case "china":
			change.Update.URL = "https://appgallery.huawei.com/app/C123"
		case "play":
			change.Update.URL = "https://play.google.com/store/apps/details?id=cn.ridge.mtb"
		case "preview":
			change.Update.URL = "https://trails.maplezhang.top/releases/ridge-18.apk"
			call("POST", "/admin/config", change, 422, nil)
			if e := os.WriteFile(filepath.Join(a.packages, "ridge-18.apk"), []byte("test fixture"), 0600); e != nil {
				t.Fatal(e)
			}
		}
		data, _ := json.Marshal(change)
		results := make(chan int, 2)
		for range 2 {
			go func() { results <- consoleRequest(a, "POST", "/admin/config", token, data).Code }()
		}
		first, second := <-results, <-results
		if !((first == 200 && second == 409) || (first == 409 && second == 200)) {
			t.Fatal("publish conflict", first, second)
		}
		next, e := rollout.Latest(ctx, auth, current.Channel)
		if e != nil || next.Revision <= current.Revision || next.Update != change.Update || next.Features.Publishing {
			t.Fatal("wrong config", next, e)
		}
		current.Revision = next.Revision
		var restored rollout.Config
		call("POST", "/admin/config", current, 200, &restored)
		if restored.Revision <= next.Revision || !restored.Features.Publishing || restored.Update.URL != "" {
			t.Fatal("rollback")
		}
	}
	call("GET", "/admin/config", nil, 200, &configs)
	if len(configs.History) != 6 {
		t.Fatal("history")
	}
	_, err := admin.Exec(ctx, `INSERT INTO auth.accounts(phone_key,last_four) SELECT decode(repeat(i,32),'hex'),'1234' FROM unnest(ARRAY['01','02']) i;
 INSERT INTO ops.activity(account_id) SELECT id FROM auth.accounts;
 INSERT INTO ops.visits(tag,channel,code) SELECT phone_key,'preview',17 FROM auth.accounts LIMIT 1;
 INSERT INTO teams.directory(name,city,intro,request_id) VALUES ('测试队','南京','',gen_random_uuid());
 INSERT INTO club.messages(owner,body,client_id) SELECT (SELECT id FROM auth.accounts ORDER BY id LIMIT 1),'消息'||i,gen_random_uuid() FROM generate_series(1,102) i;
 INSERT INTO club.messages(owner,body,client_id,parent) SELECT owner,'回复',gen_random_uuid(),id FROM club.messages WHERE id=101;
 INSERT INTO club.reports(message,rider) SELECT id,(SELECT id FROM auth.accounts ORDER BY id DESC LIMIT 1) FROM club.messages WHERE id<=101;
 INSERT INTO club.photos(message,digest,jpeg,preview) SELECT id,decode(repeat('ab',32),'hex'),decode('ffd8ffd9','hex'),decode('ffd8ffd9','hex') FROM club.messages WHERE id IN(101,102)`)
	if err != nil {
		t.Fatal(err)
	}
	var submissionID string
	if err = admin.QueryRow(ctx, `INSERT INTO route_review.items(owner,client_id,fingerprint,name,city,category,difficulty,meters,points)
	 SELECT id,gen_random_uuid(),phone_key,'公园绿道','测试','greenway',2,111,'[[30000000,120000000],[30001000,120000000]]'::jsonb FROM auth.accounts LIMIT 1 RETURNING id::text`).Scan(&submissionID); err != nil {
		t.Fatal(err)
	}
	var reviews struct {
		Items []struct{ ID, Name, Stage string }
	}
	call("GET", reviewsPath+"?offset=0", nil, 200, &reviews)
	if len(reviews.Items) != 1 || reviews.Items[0].ID != submissionID || reviews.Items[0].Stage != "pending" {
		t.Fatal("review queue")
	}
	decision := map[string]any{"id": submissionID, "action": "publish", "confirmed": false}
	call("POST", reviewsPath, decision, 400, nil)
	decision["confirmed"] = true
	call("POST", reviewsPath, decision, 200, nil)
	call("POST", reviewsPath, decision, 409, nil)
	decision["action"] = "withdraw"
	call("POST", reviewsPath, decision, 200, nil)
	var stats struct {
		Registered, NewToday, DAU, WAU, MAU, InstallsToday, Installs30, Teams, Posts, Comments, Pending int
		Days                                                                                            []struct{ Active int }
		Versions                                                                                        []struct{ Code, Installs int }
	}
	call("GET", "/admin/overview", nil, 200, &stats)
	if stats.Registered != 2 || stats.NewToday != 2 || stats.DAU != 2 || stats.WAU != 2 || stats.MAU != 2 || stats.Teams != 1 || stats.InstallsToday != 1 || stats.Installs30 != 1 || len(stats.Days) != 30 || stats.Days[29].Active != 2 || len(stats.Versions) != 1 || stats.Versions[0].Installs != 1 || stats.Posts != 102 || stats.Comments != 1 || stats.Pending != 101 {
		t.Fatalf("statistics mismatch %+v", stats)
	}
	type report struct {
		ID     string
		Count  int
		Hidden bool
	}
	var queue struct {
		Reports                   []report
		PendingTotal, HiddenTotal int
	}
	call("GET", "/admin/reports", nil, 200, &queue)
	if len(queue.Reports) != 100 || queue.PendingTotal != 101 || queue.Reports[0].ID != "101" {
		t.Fatal("first page")
	}
	call("GET", "/admin/reports?offset=100", nil, 200, &queue)
	if len(queue.Reports) != 1 || queue.Reports[0].ID != "1" || queue.PendingTotal != 101 {
		t.Fatal("second page")
	}
	photo := func(id int, status int) {
		w := call("GET", fmt.Sprintf("/admin/reports/%d/photos/0", id), nil, status, nil)
		if status == 200 && w.Header().Get("Content-Type") != "image/jpeg" {
			t.Fatal("review photo")
		}
	}
	photo(102, 404)
	photo(101, 200)
	review := func(action string, id string, count, status int) {
		t.Helper()
		call("POST", "/admin/reports", map[string]any{"id": id, "count": count, "action": action}, status, nil)
	}
	review("hide", "102", 0, 409)
	review("hide", "101", 2, 409)
	review("hide", "101", 1, 204)
	review("dismiss", "101", 1, 409)
	call("GET", "/admin/reports", nil, 200, &queue)
	if queue.PendingTotal != 100 || queue.HiddenTotal != 1 || len(queue.Reports) != 101 {
		t.Fatal("hidden pagination")
	}
	visible := func(want int) {
		var n int
		if e := auth.QueryRow(ctx, "SELECT count(*) FROM club.messages WHERE id=101 OR parent=101").Scan(&n); e != nil || n != want {
			t.Fatal("post & replies", n, e)
		}
	}
	visible(0)
	review("restore", "101", 1, 204)
	visible(2)
	photo(101, 404)
	review("dismiss", "100", 1, 204)
	call("GET", "/admin/reports", nil, 200, &queue)
	if queue.PendingTotal != 99 || queue.HiddenTotal != 0 {
		t.Fatal("dismissed")
	}
}
