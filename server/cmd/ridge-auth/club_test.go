package main

import (
	"fmt"
	"os"
	"strings"
	"testing"
)

func TestClubValidation(t *testing.T) {
	for _, c := range []clubRequest{{Action: "like"}, {Action: "publish", Text: "hi"}, {Action: "list", ID: -1}, {Action: "remove", ID: 1, Text: "a"}, {Action: "report", ID: -8}, {Action: "publish", Client: "00000000-1111-4222-8333-444444444444", Text: strings.Repeat("山", 2001)}} {
		if c.valid() {
			t.Fatal(c.Action)
		}
	}
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "POST", clubPath, "", `{"action":"list"}`), 401, nil)
	check(t, req(a, "GET", clubPath, "", ""), 405, nil)
}
func TestClubTwoSessions(t *testing.T) {
	ctx := t.Context()
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("isolated database only")
	}
	pool, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	var ok bool
	if err = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth' AND inet_server_addr() IS NULL AND NOT has_schema_privilege('ridge_api','club','USAGE')`).Scan(&ok); err != nil || !ok {
		t.Fatal("isolated test required")
	}
	a := &authAPI{store: store{pool, digest("club-test")}, slots: make(chan struct{}, 4)}
	login := func(number string) string {
		v, err := a.store.login(ctx, number)
		if err != nil {
			t.Fatal(err)
		}
		return v.Token
	}
	one := login("13900001601")
	two := login("13900001602")
	other := login("13900001601")
	post := func(token, body string, status int, dst any) {
		t.Helper()
		check(t, req(a, "POST", clubPath, token, body), status, dst)
	}
	const create = `{"action":"publish","text":"山路见","clientId":"dbe59572-3a0b-4185-b412-888888888888"}`
	var p, repeat struct{ ID int64 }
	post(one, create, 200, &p)
	post(other, create, 200, &repeat)
	if p.ID == 0 || repeat.ID != p.ID {
		t.Fatal("duplicate request")
	}
	action := func(name string, id int64) string { return fmt.Sprintf(`{"action":"%s","id":%d}`, name, id) }
	var feed struct{ Items []message }
	post(two, action("remove", p.ID), 404, nil)
	post(two, action("like", p.ID), 200, nil)
	post(two, action("like", p.ID), 200, nil)
	post(two, fmt.Sprintf(`{"action":"publish","id":%d,"text":"再约","clientId":"dbe59572-3a0b-4185-b412-777777777777"}`, p.ID), 200, nil)
	post(other, action("list", 0), 200, &feed)
	if len(feed.Items) != 1 || !feed.Items[0].Mine || feed.Items[0].Likes != 1 || feed.Items[0].Replies != 1 {
		t.Fatalf("bad thread summary %+v", feed)
	}
	post(one, action("list", p.ID), 200, &feed)
	if len(feed.Items) != 1 || feed.Items[0].Mine || feed.Items[0].Text != "再约" {
		t.Fatal("bad reply")
	}
	post(two, action("unlike", p.ID), 200, nil)
	post(two, action("report", p.ID), 200, nil)
	post(two, action("list", 0), 200, &feed)
	if len(feed.Items) != 0 {
		t.Fatal("reported post visible")
	}
	post(other, action("remove", p.ID), 200, nil)
	post(one, action("list", p.ID), 200, &feed)
	if len(feed.Items) != 0 {
		t.Fatal("orphan reply")
	}
	if err = a.store.logout(ctx, one); err != nil {
		t.Fatal(err)
	}
	post(one, action("list", 0), 401, nil)
}
