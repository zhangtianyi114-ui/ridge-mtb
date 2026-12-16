package main

import (
	"encoding/json"
	"github.com/jackc/pgx/v5/pgxpool"
	"os"
	"testing"
)

func TestRouteModeration(t *testing.T) {
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" || os.Getenv("RIDGE_USER_TEST_DSN") == "" {
		t.Skip("isolated database only")
	}
	ctx := t.Context()
	db, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	var ok bool
	if db.QueryRow(ctx, "SELECT current_database()='ridge_local' AND current_user='ridge_auth' AND inet_server_addr() IS NULL").Scan(&ok) != nil || !ok {
		t.Fatal("isolated database required")
	}
	role := func(name string) *pgxpool.Pool {
		conn, e := pgxpool.New(ctx, os.Getenv("RIDGE_USER_TEST_DSN")+" options='-c role="+name+"'")
		if e != nil {
			t.Fatal(e)
		}
		t.Cleanup(conn.Close)
		return conn
	}
	admin, public := role("ridge_console"), role("ridge_api")
	a := &authAPI{store: store{db, digest("route-tests")}, slots: make(chan struct{}, 3)}
	login := func(number string) string {
		v, e := a.store.login(ctx, number)
		if e != nil {
			t.Fatal(e)
		}
		return v.Token
	}
	one, two := login("13900009871"), login("13900009872")
	post := func(tok string, body routeRequest, status int) map[string]any {
		t.Helper()
		raw, _ := json.Marshal(body)
		w := req(a, "POST", submissionPath, tok, string(raw))
		var out map[string]any
		if w.Code != status {
			t.Fatalf("expected %d, got %d %s", status, w.Code, w.Body.String())
		}
		if status == 200 {
			check(t, w, 200, &out)
		}
		return out
	}
	in := routeRequest{Action: "submit", ClientID: "0385e469-b853-47fe-afe0-520bb312d980", Name: "隔离测试绿道", City: "测试市", Category: "greenway", Difficulty: 2, Points: [][]int{{30000000, 120000000}, {30001200, 120000300}}}
	post("", in, 401)
	post(one, in, 422)
	in.Confirmed = true
	in.Points[0] = append(in.Points[0], 1234)
	post(one, in, 422)
	in.Points[0] = in.Points[0][:2]
	id := post(one, in, 200)["id"].(string)
	if post(one, in, 200)["id"] != id {
		t.Fatal("duplicate")
	}
	in.Difficulty = 3
	post(one, in, 409)
	list := func(tok string) []any { return post(tok, routeRequest{Action: "list"}, 200)["items"].([]any) }
	if len(list(two)) != 0 || len(list(one)) != 1 {
		t.Fatal("owner isolation")
	}
	visible := func(want bool) {
		t.Helper()
		var found bool
		if e := public.QueryRow(ctx, "SELECT exists(SELECT 1 FROM ridge.public_trails WHERE name=$1 AND category='greenway' AND jsonb_array_length(points)=2)", in.Name).Scan(&found); e != nil || found != want {
			t.Fatalf("visible %v %v", found, e)
		}
	}
	change := func(next string) {
		t.Helper()
		tag, e := admin.Exec(ctx, "UPDATE route_review.items SET stage=$1 WHERE id::text=$2 AND stage='pending'", next, id)
		if e != nil || tag.RowsAffected() != 1 {
			t.Fatal(tag, e)
		}
	}
	visible(false)
	change("published")
	visible(true)
	withdraw := routeRequest{Action: "withdraw", Confirmed: true, ID: id}
	post(two, withdraw, 404)
	visible(true)
	post(one, withdraw, 200)
	visible(false)
	post(one, withdraw, 200)
	in.ClientID = "0385e469-b853-47fe-afe0-520bb312d981"
	id = post(one, in, 200)["id"].(string)
	change("returned")
	visible(false)
	if list(one)[0].(map[string]any)["stage"] != "returned" {
		t.Fatal("missing return")
	}
}
