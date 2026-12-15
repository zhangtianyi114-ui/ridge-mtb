package main

import (
	"crypto/rand"
	"encoding/json"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

const traceHeader = `<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><metadata><name>PRIVATE</name></metadata><trk><trkseg>`
const traceEnd = `</trkseg></trk></gpx>`
const tracePt = `<trkpt lat="30" lon="110"><ele>345.66</ele><time>2020-01-01T04:00:00Z</time></trkpt>`
const tracePt2 = `<trkpt lat="30.001" lon="110"/>`
const testTrace = traceHeader + tracePt + tracePt2 + traceEnd

func TestParkGeometry(t *testing.T) {
	for _, prefix := range []string{"", "\ufeff", `<?xml version="1.0" encoding="utf-8"?>`} {
		shape, ok := geometry(prefix + testTrace)
		if !ok || shape.Metres != 111 || string(shape.Points) != "[[30000000,110000000,3457],[30001000,110000000,null]]" {
			t.Fatal("normalized geometry", shape.Metres, string(shape.Points))
		}
	}
	for i, raw := range []string{"", testTrace + testTrace, "x" + testTrace, testTrace + "abc", traceHeader + tracePt + traceEnd,
		traceHeader + tracePt + tracePt + traceEnd, traceHeader + tracePt + "</trkseg><trkseg>" + tracePt2 + traceEnd,
		traceHeader + tracePt + strings.Repeat(tracePt2, 5000) + traceEnd, traceHeader + strings.Repeat(" ", 1<<20) + tracePt + tracePt2 + traceEnd,
		traceHeader + tracePt + `<trkpt lat="30.030" lon="110"/>` + traceEnd,
		`<!DOCTYPE gpx>` + testTrace, strings.Replace(testTrace, "30.001", "90", 1), strings.Replace(testTrace, "345.66", "NaN", 1),
		strings.Replace(testTrace, "345.66", "9000.1", 1), strings.Replace(testTrace, `lat="30"`, `lon="111"`, 1),
		strings.Replace(testTrace, "30.001", "-Inf", 1), strings.Replace(testTrace, "110", "300", 1), strings.Replace(testTrace, "</trk>", "", 1),
		strings.Replace(testTrace, "</gpx>", "<rte/></gpx>", 1), strings.Replace(testTrace, "</ele>", "</ele><ele>0</ele>", 1),
	} {
		if _, ok := geometry(raw); ok {
			t.Fatal("invalid trace accepted", i)
		}
	}
}
func TestParkBoundaries(t *testing.T) {
	key := make([]byte, 32)
	rand.Read(key)
	a := &server{key: key}
	token := issue(key, time.Now())
	for _, path := range []string{"/admin/trails", "/admin/trails/1", "/admin/trails?offset=0"} {
		if consoleRequest(a, "GET", path, "", nil).Code != 401 {
			t.Fatal("guest", path)
		}
	}
	if consoleRequest(a, "GET", "/trails.js", "", nil).Code != 200 {
		t.Fatal("missing preview")
	}
	for _, path := range []string{"/admin/trails/001", "/admin/trails/0", "/admin/trails/1/2", "/admin/trails?offset=-30", "/admin/trails?offset=01", "/admin/trails/1?offset=2"} {
		status := consoleRequest(a, "GET", path, token, nil).Code
		if status != 400 && status != 404 {
			t.Fatal("invalid path", path)
		}
	}
	for _, b := range []string{`{"action":"publish","id":"1","revision":1}`, `{"action":"withdraw","id":"1","revision":1,"confirmed":false}`, `{"action":"condition","id":"1","revision":1,"status":"closed","advisory":"","confirmed":true}`,
		`{"action":"save","id":"0","revision":0,"name":"x"}`, `{"action":"publish","id":"1","revision":1,"confirmed":true,"gpx":"x"}`,
	} {
		if consoleRequest(a, "POST", "/admin/trails", token, []byte(b)).Code != 422 {
			t.Fatal("bad body", b)
		}
	}
}

func TestParkPublication(t *testing.T) {
	ctx := t.Context()
	dsn := os.Getenv("RIDGE_PARK_TEST_DSN")
	if dsn == "" {
		t.Skip("requires temporary ridge_park")
	}
	connect := func(role string) *pgxpool.Pool {
		source := dsn
		if role != "" {
			source += " options='-c role=" + role + "'"
		}
		db, err := pgxpool.New(ctx, source)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(db.Close)
		var ok bool
		if err := db.QueryRow(ctx, `SELECT current_database()='ridge_park' AND inet_server_addr() IS NULL AND ($1='' OR current_user=$1)`, role).Scan(&ok); err != nil || !ok {
			t.Fatal("requires isolated role", role, err)
		}
		return db
	}
	db, reader, admin := connect("ridge_console"), connect("ridge_api"), connect("")
	if _, err := db.Exec(ctx, "SELECT * FROM ridge.trails"); err == nil {
		t.Fatal("console may not modify legacy route data")
	}
	if _, err := reader.Exec(ctx, "SELECT permission FROM ops.park_trails"); err == nil {
		t.Fatal("public reader sees permission")
	}
	key := make([]byte, 32)
	rand.Read(key)
	a := &server{db, key, t.TempDir()}
	token := issue(key, time.Now())
	call := func(path string, in any, status int) map[string]any {
		t.Helper()
		method := "GET"
		var data []byte
		if in != nil {
			method = "POST"
			data, _ = json.Marshal(in)
		}
		w := consoleRequest(a, method, path, token, data)
		if w.Code != status {
			t.Fatalf("%s got %d want %d: %.240s (%v)", path, w.Code, status, w.Body.String(), in)
		}
		var row map[string]any
		if err := json.Unmarshal(w.Body.Bytes(), &row); err != nil {
			t.Fatal(err)
		}
		return row
	}
	const path = "/admin/trails"
	save := map[string]any{"id": "0", "revision": 0, "action": "save", "name": "坡道", "park": "首个车场", "city": "杭州", "difficulty": 1,
		"ascentM": 0, "description": "测试", "status": "open", "advisory": "已开放", "permission": "CONFIDENTIAL", "expires": "2099-12-31", "gpx": "<gpx/>"}
	if call(path, save, 422)["error"] != "invalid_gpx" {
		t.Fatal("bad geometry")
	}
	save["gpx"] = testTrace
	save["permission"] = ""
	call(path, save, 422)
	save["permission"] = "CONFIDENTIAL"
	draft := call(path, save, 200)
	if draft["stage"] != "draft" || draft["distanceM"] != float64(111) || draft["revision"] != float64(1) || draft["samples"] != float64(2) {
		t.Fatal("invalid draft", draft)
	}
	id := draft["id"].(string)
	check := func(status string) {
		t.Helper()
		var data string
		if err := reader.QueryRow(ctx, `SELECT coalesce(json_agg(t)::text,'[]') FROM ridge.public_trails t`).Scan(&data); err != nil {
			t.Fatal(err)
		}
		if strings.Contains(data, "CONFIDENTIAL") || strings.Contains(data, "PRIVATE") || strings.Contains(data, "2020-01-01") || strings.Contains(data, "permission") {
			t.Fatal("private field disclosed")
		}
		if status == "" {
			if data != "[]" {
				t.Fatal("unpublished")
			}
			return
		}
		var list []struct {
			Status, Advisory string
			Points           []any
		}
		if e := json.Unmarshal([]byte(data), &list); e != nil || len(list) != 1 || list[0].Status != status || len(list[0].Points) != 2 || (status == "unknown" && list[0].Advisory != "") {
			t.Fatal("public projection", e, data)
		}
	}
	check("")
	if !strings.Contains(call(path+"/"+id, nil, 200)["permission"].(string), "CONFIDENTIAL") {
		t.Fatal("private detail")
	}
	page := call(path+"?offset=0", nil, 200)
	if page["total"] != float64(1) || page["items"].([]any)[0].(map[string]any)["points"] != nil {
		t.Fatal("list projection", page)
	}
	if len(call(path+"?offset=30", nil, 200)["items"].([]any)) != 0 {
		t.Fatal("pagination")
	}
	save["id"], save["revision"] = id, 1
	delete(save, "gpx")
	edit := call(path, save, 200)
	if edit["samples"] != float64(2) || edit["revision"] != float64(2) {
		t.Fatal("preserve track", edit)
	}
	call(path, save, 409)
	action := map[string]any{"action": "publish", "confirmed": true, "id": id, "revision": 2}
	payload, _ := json.Marshal(action)
	out := make(chan int, 2)
	for range 2 {
		go func() { out <- consoleRequest(a, "POST", path, token, payload).Code }()
	}
	x, y := <-out, <-out
	if x+y != 609 || x != 200 && y != 200 {
		t.Fatal("lost update", x, y)
	}
	check("open")
	save["revision"] = 3
	call(path, save, 409)
	if _, e := admin.Exec(ctx, `UPDATE ridge.trails SET checked_at=now()-interval '7 days'`); e != nil {
		t.Fatal(e)
	}
	check("unknown")
	action["action"], action["revision"], action["status"], action["advisory"] = "condition", 4, "closed", "雨后维护"
	call(path, action, 200)
	check("closed")
	if _, e := admin.Exec(ctx, `UPDATE ridge.trails SET checked_at=now()-interval '30 days'`); e != nil {
		t.Fatal(e)
	}
	check("closed")
	delete(action, "status")
	delete(action, "advisory")
	action["action"], action["revision"] = "withdraw", 6
	call(path, action, 200)
	check("")
	save["revision"], save["expires"] = 7, "2001-01-01"
	call(path, save, 200)
	action["action"], action["revision"] = "publish", 8
	if call(path, action, 422)["error"] != "expired_permission" {
		t.Fatal("rights check")
	}
	check("")
	today := time.Now().In(time.FixedZone("CST", 28800)).Format(time.DateOnly)
	save["revision"], save["expires"] = 8, today
	call(path, save, 200)
	action["revision"] = 9
	call(path, action, 200)
	check("open")
	if _, e := admin.Exec(ctx, `UPDATE ridge.trails SET expires=expires-1`); e != nil {
		t.Fatal(e)
	}
	check("")
	var total int
	if err := admin.QueryRow(ctx, "SELECT count(*) FROM ops.park_history").Scan(&total); err != nil || total != 11 {
		t.Fatal("audit", total, err)
	}
}
