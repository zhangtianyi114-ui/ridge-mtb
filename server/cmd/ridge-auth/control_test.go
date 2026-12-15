package main

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"strings"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"
	"ridge/internal/rollout"
)

func TestMobilePolicyAndMetrics(t *testing.T) {
	dsn := os.Getenv("RIDGE_CONTROL_TEST_DSN")
	if dsn == "" {
		t.Skip("isolated control database only")
	}
	ctx := t.Context()
	owner, err := pgxpool.New(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer owner.Close()
	pool, err := openDatabase(ctx, dsn+" options='-c role=ridge_auth'")
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	var isolated bool
	if err = pool.QueryRow(ctx, `SELECT current_database()='ridge_control' AND current_user='ridge_auth' AND inet_server_addr() IS NULL`).Scan(&isolated); err != nil || !isolated {
		t.Fatal("isolated control test required")
	}
	a := &authAPI{store: store{pool, digest("control test")}, slots: make(chan struct{}, 5)}
	expect := func(sql string) {
		t.Helper()
		var ok bool
		if e := owner.QueryRow(ctx, sql).Scan(&ok); e != nil || !ok {
			t.Fatal(sql, e)
		}
	}
	exec := func(sql string) {
		t.Helper()
		if _, e := owner.Exec(ctx, sql); e != nil {
			t.Fatal(e)
		}
	}
	user, err := a.store.login(ctx, "13900008101")
	if err != nil {
		t.Fatal(err)
	}
	again, err := a.store.login(ctx, "13900008101")
	if err != nil {
		t.Fatal(err)
	}
	post := func(channel, path, body string, status int) {
		t.Helper()
		w := httptest.NewRecorder()
		r := httptest.NewRequest("POST", path, strings.NewReader(body))
		r.Header.Set("Content-Type", "application/json; charset=utf-8")
		r.Header.Set("X-Ridge-Peer", "192.0.2.15")
		r.Header.Set("X-Ridge-Channel", channel)
		r.Header.Set("Authorization", "Bearer "+user.Token)
		a.ServeHTTP(w, r)
		check(t, w, status, nil)
		if status == 503 && !strings.Contains(w.Body.String(), "feature_paused") {
			t.Fatal(w.Body.String())
		}
	}
	for _, tag := range []string{"preview", "china", "play"} {
		var config rollout.Config
		check(t, req(a, "GET", configPrefix+tag, "", ""), 200, &config)
		if !config.Valid() || config.Channel != tag || !config.Features.Publishing {
			t.Fatal("invalid config", tag)
		}
	}
	check(t, req(a, "GET", configPrefix+"unknown", "", ""), 404, nil)
	check(t, req(a, "GET", configPrefix+"play?extra=1", "", ""), 400, nil)
	check(t, req(a, "GET", checkWeatherPath, "", ""), 204, nil)
	const data = `{"channel":"preview","code":17,"installation":"831e1903-0ad5-43a5-a65e-700710b43b55"}`
	for _, p := range []string{data, data, strings.Replace(data, "17,", "18,", 1)} {
		check(t, req(a, "POST", pulsePath, "", p), 204, nil)
	}
	for _, p := range []string{strings.Replace(data, "preview", "unknown", 1), strings.Replace(data, "43a5", "13a5", 1), strings.Replace(data, "17,", "0,", 1), strings.Replace(data, "}", `,"extra":1}`, 1)} {
		check(t, req(a, "POST", pulsePath, "", p), 400, nil)
	}
	expect(`SELECT count(*)=1 AND bool_and(code=18 AND octet_length(tag)=32 AND day=(now() AT TIME ZONE 'Asia/Shanghai')::date) FROM ops.visits`)
	expect("SELECT registered=1 AND new_today=1 AND dau=0 AND installs_today=1 AND installs_30=1 FROM ops.summary")
	check(t, req(a, "GET", mePath, "", ""), 401, nil)
	post("preview", clubPath, `{"action":"missing"}`, 400)
	expect("SELECT count(*)=0 FROM ops.activity")
	check(t, req(a, "GET", mePath, user.Token, ""), 200, nil)
	check(t, req(a, "GET", mePath, again.Token, ""), 200, nil)
	expect("SELECT dau=1 AND wau=1 AND mau=1 FROM ops.summary")
	const publish = `{"action":"publish","text":"林道情况","clientId":"449f5b09-56b1-4134-aee4-bfed59e29a03"}`
	post("china", clubPath, publish, 200)
	exec(`INSERT INTO ops.releases(channel,notice,publishing,team_creation,cloud_backup,weather,code,name,minimum,url,notes)
 SELECT channel,'临时维护',false,false,false,false,code,name,minimum,url,notes FROM ops.latest WHERE channel='preview'`)
	for _, c := range []string{"preview", ""} {
		post(c, clubPath, publish, 503)
		post(c, teamsPath, `{"action":"create","name":"林道队","city":"杭州","clientId":"`+testTeamKey+`"}`, 503)
		post(c, backupPath, `{"action":"put","confirmed":true}`, 503)
		for _, path := range []string{clubPath, teamsPath, backupPath} {
			post(c, path, `{"action":"list"}`, 200)
		}
	}
	post("china", clubPath, publish, 200)
	post("invalid", clubPath, publish, 400)
	check(t, req(a, "GET", checkWeatherPath, "", ""), 503, nil)
	var active rollout.Config
	w := req(a, "GET", configPrefix+"preview", "", "")
	if json.Unmarshal(w.Body.Bytes(), &active) != nil || active.Notice != "临时维护" || active.Features != (rollout.Features{}) {
		t.Fatal("maintenance not published")
	}
	exec(`INSERT INTO ops.activity SELECT day-n,account_id FROM ops.activity CROSS JOIN (VALUES(34),(35)) days(n);
 INSERT INTO ops.visits SELECT day-n,tag,channel,code FROM ops.visits CROSS JOIN (VALUES(34),(35)) days(n)`)
	if _, err = pool.Exec(ctx, "SELECT ops.prune()"); err != nil {
		t.Fatal(err)
	}
	expect(`SELECT (SELECT count(*) FROM ops.activity)=2 AND (SELECT count(*) FROM ops.visits)=2 AND (SELECT max(day)-min(day) FROM ops.visits)=34`)
	exec("DELETE FROM auth.accounts")
	expect("SELECT registered=0 AND dau=0 AND mau=0 AND installs_today=1 FROM ops.summary")
}
