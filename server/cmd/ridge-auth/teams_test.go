package main

import (
	"fmt"
	"os"
	"strings"
	"testing"
)

const testTeamKey = "ab77ba82-f6bb-48bf-b449-8d9236c11557"

func TestTeamValidation(t *testing.T) {
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "GET", teamsPath, "", ""), 405, nil)
	check(t, req(a, "POST", teamsPath, "", `{"action":"list"}`), 401, nil)
	for _, x := range []teamRequest{
		{Action: "create", Name: " 小山 ", City: "杭", Intro: "第一行\n第二行", Client: testTeamKey},
		{Action: "detail", ID: 1}, {Action: "list", Query: "%_", Mine: true, Cursor: 1},
		{Action: "join", ID: 1}, {Action: "leave", ID: 1, Close: true},
	} {
		if !x.valid() {
			t.Fatal(x)
		}
	}
	for _, x := range []teamRequest{
		{Action: "create", Name: " 单 ", City: "杭", Client: testTeamKey},
		{Action: "create", Name: "小山", City: "", Client: testTeamKey},
		{Action: "create", Name: "小山", City: "杭州", Client: "key"},
		{Action: "create", Name: "小山", City: "杭州", Client: testTeamKey, Intro: strings.Repeat("山", 181)},
		{Action: "create", Name: "山\u202e水", City: "杭州", Client: testTeamKey},
		{Action: "join", ID: -1}, {Action: "join", ID: 1, Close: true}, {Action: "leave"}, {Action: "leave", ID: 1, Mine: true},
		{Action: "list", Query: strings.Repeat("a", 49)}, {Action: "list", Cursor: -1}, {Action: "detail", ID: 1, Client: testTeamKey},
		{Action: "other", ID: 1},
	} {
		if x.valid() {
			t.Fatal(x)
		}
	}
}

func TestTeamsIsolated(t *testing.T) {
	ctx := t.Context()
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("use tests/isolated.sh")
	}
	pool, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	var ok bool
	err = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth'
  AND inet_server_addr() IS NULL AND NOT has_schema_privilege('ridge_api','teams','USAGE')
  AND NOT has_table_privilege('ridge_auth','teams.directory','DELETE')
  AND NOT has_column_privilege('ridge_auth','teams.directory','creator','UPDATE')`).Scan(&ok)
	if err != nil || !ok {
		t.Fatal("requires isolated database with limited team permissions")
	}
	a := &authAPI{store: store{pool, digest("team-tests")}, slots: make(chan struct{}, 5)}
	login := func(number string) session {
		x, e := a.store.login(ctx, number)
		if e != nil {
			t.Fatal(e)
		}
		return x
	}
	one, other, two := login("13900001701"), login("13900001701"), login("13900001702")
	post := func(user session, body string, status int, dst any) {
		t.Helper()
		w := req(a, "POST", teamsPath, user.Token, body)
		check(t, w, status, dst)
		for _, hidden := range []string{one.Account.ID, two.Account.ID, testTeamKey, "lastFour", "139000017"} {
			if strings.Contains(w.Body.String(), hidden) {
				t.Fatal("unexpected account or client field")
			}
		}
	}
	create := `{"action":"create","name":" 石径 MTB ","city":"安吉","intro":"周末林道","clientId":"` + testTeamKey + `"}`
	post(one, `{"action":"join","id":1,"rider":"other"}`, 400, nil)
	var created, repeat struct{ ID int64 }
	post(one, create, 200, &created)
	post(other, create, 200, &repeat)
	if created.ID <= 0 || created.ID != repeat.ID {
		t.Fatal("duplicate creation")
	}
	post(other, strings.Replace(create, "安吉", "杭州", 1), 409, nil)
	post(two, strings.Replace(create, "MTB", "mtb", 1), 409, nil)
	action := func(verb string) string { return fmt.Sprintf(`{"action":"%s","id":%d}`, verb, created.ID) }
	var page teamPage
	post(two, `{"action":"list","q":"%"}`, 200, &page)
	if len(page.Items) != 0 {
		t.Fatal("wildcard match")
	}
	post(two, `{"action":"list","q":"安吉"}`, 200, &page)
	if len(page.Items) != 1 || page.Items[0].Name != "石径 MTB" || page.Items[0].Joined || page.Items[0].Count != 1 {
		t.Fatal("city search")
	}
	post(two, `{"action":"list","mine":true}`, 200, &page)
	if len(page.Items) != 0 {
		t.Fatal("not a member")
	}
	var detail teamDetails
	post(two, action("detail"), 200, &detail)
	if len(detail.Members) != 0 || detail.Team.Joined || detail.Team.Captain {
		t.Fatal("outsider roster")
	}
	post(one, action("detail"), 200, &detail)
	if len(detail.Members) != 1 || !detail.Team.Captain || !detail.Members[0].Mine {
		t.Fatal("creator not captain")
	}
	post(one, action("leave"), 409, nil)
	join := action("join")
	done := make(chan int, 4)
	for range 4 {
		go func() { done <- req(a, "POST", teamsPath, two.Token, join).Code }()
	}
	for range 4 {
		if <-done != 200 {
			t.Fatal("parallel join")
		}
	}
	post(two, `{"action":"list","q":"mtb","mine":true}`, 200, &page)
	if len(page.Items) != 1 || !page.Items[0].Joined || page.Items[0].Count != 2 {
		t.Fatal("duplicate membership")
	}
	closeTeam := fmt.Sprintf(`{"action":"leave","id":%d,"close":true}`, created.ID)
	post(other, closeTeam, 409, nil)
	post(two, action("detail"), 200, &detail)
	if len(detail.Members) != 2 || !detail.Members[0].Captain || !detail.Members[1].Mine || detail.Team.Captain {
		t.Fatal("stale disband affected team")
	}
	afterExit := exerciseOutings(t, post, one, other, two, created.ID)
	post(one, action("leave"), 200, nil)
	afterExit()
	post(other, action("leave"), 200, nil)
	post(other, action("detail"), 200, &detail)
	if len(detail.Members) != 0 || detail.Team.Joined {
		t.Fatal("roster still visible after exit")
	}
	post(two, action("detail"), 200, &detail)
	if len(detail.Members) != 1 || !detail.Team.Captain || !detail.Members[0].Mine {
		t.Fatal("captain not transferred")
	}
	post(two, closeTeam, 200, nil)
	post(two, closeTeam, 200, nil)
	post(one, join, 404, nil)
	post(one, action("detail"), 404, nil)
	post(one, create, 409, nil)
	post(one, `{"action":"list"}`, 200, &page)
	if len(page.Items) != 0 {
		t.Fatal("closed team discoverable")
	}
	post(two, create, 200, &repeat)
	if repeat.ID == created.ID {
		t.Fatal("team identity reused")
	}
	if err = a.store.logout(ctx, one.Token); err != nil {
		t.Fatal(err)
	}
	post(one, `{"action":"list"}`, 401, nil)
}

func TestTeamPagination(t *testing.T) {
	ctx := t.Context()
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("use tests/isolated.sh")
	}
	pool, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	var ok bool
	err = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth'
  AND inet_server_addr() IS NULL`).Scan(&ok)
	if err != nil || !ok {
		t.Fatal("requires isolated database")
	}
	s := store{pool, digest("team-pagination")}
	me, err := s.login(ctx, "13900001800")
	if err != nil {
		t.Fatal(err)
	}
	uid := me.Account.ID
	// Seed only the disposable database, using the same database role as the API.
	_, err = pool.Exec(ctx, `WITH seed AS (
 INSERT INTO teams.directory (creator,request_id,name,city,intro)
 SELECT $1,gen_random_uuid(),'山径车队'||i,'分页市','' FROM generate_series(1,21) i
 RETURNING id)
 INSERT INTO teams.members(team,rider) SELECT id,$1 FROM seed`, uid)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(ctx, "UPDATE teams.directory SET closed_at=now() WHERE creator=$1", uid)
	q := teamRequest{Mine: true, Query: "分页市"}
	first, err := s.listTeams(ctx, uid, q)
	if err != nil || len(first.Items) != 20 || first.Cursor != first.Items[19].ID {
		t.Fatalf("first page %v", err)
	}
	q.Cursor = first.Cursor
	second, err := s.listTeams(ctx, uid, q)
	if err != nil || len(second.Items) != 1 || second.Cursor != 0 || second.Items[0].ID >= q.Cursor {
		t.Fatalf("next page %v", err)
	}
	id := first.Items[0].ID
	_, err = pool.Exec(ctx, `WITH seed AS (
 INSERT INTO auth.accounts(phone_key,last_four)
 SELECT sha256(('team-page'||i)::bytea),'8071' FROM generate_series(1,20) i RETURNING id)
 INSERT INTO teams.members(team,rider) SELECT $1,id FROM seed`, id)
	if err != nil {
		t.Fatal(err)
	}
	// More than one page sharing a start time must keep stable order.
	_, err = pool.Exec(ctx, `INSERT INTO teams.outings(team,host,request_id,title,meeting,notes,starts_at)
    SELECT $1,$2,gen_random_uuid(),'分页约骑'||i,'集合点','',date_trunc('second',now())+interval '1 hour'
    FROM generate_series(1,21) i`, id, uid)
	if err != nil {
		t.Fatal(err)
	}
	rides, err := s.outings(ctx, uid, teamRequest{ID: id})
	if err != nil || len(rides.Items) != 20 || rides.Cursor != rides.Items[19].Event {
		t.Fatalf("outings page %v", err)
	}
	last, err := s.outings(ctx, uid, teamRequest{ID: id, Cursor: rides.Cursor})
	if err != nil || len(last.Items) != 1 || last.Cursor != 0 || last.Items[0].Event <= rides.Cursor {
		t.Fatalf("outings tail %v", err)
	}
	roster, err := s.teamDetail(ctx, uid, teamRequest{ID: id})
	if err != nil || len(roster.Members) != 20 || roster.Cursor == 0 || !roster.Members[0].Captain || roster.Team.Count != 21 {
		t.Fatalf("roster %v", err)
	}
	tail, err := s.teamDetail(ctx, uid, teamRequest{ID: id, Cursor: roster.Cursor})
	if err != nil || len(tail.Members) != 1 || tail.Cursor != 0 || tail.Members[0].Captain || tail.Members[0].Mine {
		t.Fatalf("roster tail %v", err)
	}
}
