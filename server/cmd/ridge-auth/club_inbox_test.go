package main

import (
	"fmt"
	"os"
	"strings"
	"testing"
)

func TestInboxValidation(t *testing.T) {
	for _, in := range []clubRequest{{Action: "inbox"}, {Action: "inbox", Before: 91}} {
		if !in.valid() {
			t.Fatal("valid cursor rejected")
		}
	}
	for _, in := range []clubRequest{{Action: "inbox", ID: 1}, {Action: "inbox", Before: -1}, {Action: "inbox", Text: "private"}, {Action: "inbox", Client: "someone"}} {
		if in.valid() {
			t.Fatal("forged inbox fields accepted")
		}
	}
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "POST", clubPath, "", `{"action":"inbox"}`), 401, nil)
}

func TestInboxIsolated(t *testing.T) {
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
	if err = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth'
    AND inet_server_addr() IS NULL AND NOT has_schema_privilege('ridge_api','club','USAGE')`).Scan(&safe); err != nil || !safe {
		t.Fatal("requires isolated test database")
	}
	a := &authAPI{store: store{pool, digest("inbox-test")}, slots: make(chan struct{}, 4)}
	login := func(phone string) session {
		s, e := a.store.login(ctx, phone)
		if e != nil {
			t.Fatal(e)
		}
		return s
	}
	one, two, other := login("13900001801"), login("13900001802"), login("13900001801")
	defer func() {
		if _, e := pool.Exec(ctx, "DELETE FROM club.messages WHERE owner IN ($1,$2)", one.Account.ID, two.Account.ID); e != nil {
			t.Error(e)
		}
	}()
	send := func(s session, body string, status int, dst any) {
		t.Helper()
		w := req(a, "POST", clubPath, s.Token, body)
		check(t, w, status, dst)
		for _, raw := range []string{one.Account.ID, two.Account.ID, one.Token, two.Token, "139000018", "lastFour", "clientId", "owner", "rider"} {
			if strings.Contains(w.Body.String(), raw) {
				t.Fatal("leaked private field")
			}
		}
	}
	inbox := func(s session, before int64) clubInboxPage {
		t.Helper()
		var page clubInboxPage
		send(s, fmt.Sprintf(`{"action":"inbox","before":%d}`, before), 200, &page)
		if page.Items == nil {
			t.Fatal("items must be an array")
		}
		return page
	}
	act := func(s session, action string, id int64) {
		send(s, fmt.Sprintf(`{"action":"%s","id":%d}`, action, id), 200, nil)
	}
	create := func(s session, parent int64, body string) int64 {
		t.Helper()
		var id int64
		e := pool.QueryRow(ctx, `INSERT INTO club.messages(owner,client_id,parent,body)
             VALUES($1,gen_random_uuid(),nullif($2::bigint,0),$3) RETURNING id`, s.Account.ID, parent, body).Scan(&id)
		if e != nil {
			t.Fatal(e)
		}
		return id
	}
	send(one, `{"action":"inbox","id":2}`, 400, nil)
	send(one, `{"action":"inbox","owner":"unknown"}`, 400, nil)
	id := create(one, 0, "周六骑行")
	act(other, "like", id)
	create(other, id, "自己补充")
	if len(inbox(one, 0).Items) != 0 {
		t.Fatal("self-interaction appeared")
	}
	act(two, "like", id)
	act(two, "like", id)
	reply := create(two, id, "早点出门")
	last := create(two, id, "带上补给")
	page := inbox(other, 0)
	if len(page.Items) != 1 || page.Before != 0 {
		t.Fatal("one thread should produce one notice")
	}
	item := page.Items[0]
	if item.ID != id || item.Thread != id || item.Text != "周六骑行" || item.Likes != 1 || item.Replies != 2 || item.Latest == nil ||
		item.Latest.Text != "带上补给" || !strings.HasPrefix(item.Latest.Name, "骑友 ") || item.Latest.At.IsZero() {
		t.Fatal("wrong summary")
	}
	if len(inbox(two, 0).Items) != 0 {
		t.Fatal("received someone else's activity")
	}
	act(one, "like", reply)
	page = inbox(two, 0)
	if len(page.Items) != 1 || page.Items[0].Thread != id || page.Items[0].ID != reply || page.Items[0].Latest != nil || page.Items[0].Likes != 1 {
		t.Fatal("like on a comment must link to the original post")
	}
	var thread struct {
		Parent *message
		Items  []message
	}
	lookup := fmt.Sprintf(`{"action":"list","id":%d}`, id)
	send(two, lookup, 200, &thread)
	if thread.Parent == nil || thread.Parent.ID != id || thread.Parent.Mine || len(thread.Items) != 3 {
		t.Fatal("missing or incorrect parent")
	}
	act(two, "report", id)
	if len(inbox(two, 0).Items) != 0 {
		t.Fatal("reported parent visible through a liked reply")
	}
	send(two, lookup, 200, &thread)
	if thread.Parent != nil || len(thread.Items) != 0 {
		t.Fatal("hidden parent leaked")
	}
	act(one, "report", last)
	page = inbox(one, 0)
	if len(page.Items) != 1 || page.Items[0].Replies != 1 || page.Items[0].Latest == nil || page.Items[0].Latest.Text != "早点出门" {
		t.Fatal("reported reply visible")
	}
	act(two, "unlike", id)
	act(two, "remove", reply)
	if len(inbox(one, 0).Items) != 0 {
		t.Fatal("removed interactions still visible")
	}
	ids := make([]int64, 17)
	for i := range ids {
		ids[i] = create(one, 0, fmt.Sprintf("骑行 %d", i))
		act(two, "like", ids[i])
	}
	create(two, ids[0], "这条最早的帖子收到了新评论")
	first := inbox(one, 0)
	if len(first.Items) != 15 || first.Before <= 0 || first.Items[0].ID != ids[0] {
		t.Fatal("first page or order")
	}
	next := inbox(other, first.Before)
	if len(next.Items) != 2 || next.Before != 0 {
		t.Fatal("last page")
	}
	seen := map[int64]bool{}
	for _, n := range append(first.Items, next.Items...) {
		seen[n.ID] = true
	}
	for _, m := range ids {
		if !seen[m] {
			t.Fatal("duplicate or missing notification")
		}
	}
	act(one, "remove", ids[0])
	if inbox(one, 0).Items[0].ID != ids[16] {
		t.Fatal("deleted post still visible")
	}
	if err = a.store.logout(ctx, one.Token); err != nil {
		t.Fatal(err)
	}
	send(one, `{"action":"inbox"}`, 401, nil)
}
