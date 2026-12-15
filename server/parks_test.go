package main

import (
	"encoding/json"
	"os"
	"strings"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"
)

func TestPublicParksParameters(t *testing.T) {
	for _, path := range []string{"/v1/trails?park=0", "/v1/trails?park=01", "/v1/trails?park=1&park=1", "/v1/trails/1?park=1", "/v1/community/posts?park=1"} {
		if request(newAPI(nil), "GET", path, "").Code != 400 {
			t.Fatal(path)
		}
	}
	q, status := parseQuery("/v1/trails", "park=1&limit=10&cursor=2")
	if !q.parks || status != 0 || q.limit != 10 || q.before != 2 {
		t.Fatal("lost parameter")
	}
}
func TestPublicParkFiltering(t *testing.T) {
	ctx := t.Context()
	dsn := os.Getenv("RIDGE_USER_TEST_DSN")
	if dsn == "" {
		t.Skip("requires isolated database")
	}
	admin, err := pgxpool.New(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer admin.Close()
	var ok bool
	if err := admin.QueryRow(ctx, `SELECT current_database()='ridge_local' AND inet_server_addr() IS NULL`).Scan(&ok); err != nil || !ok {
		t.Fatal("test database only")
	}
	db, err := database(ctx, os.Getenv("RIDGE_TEST_DSN"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	api := newAPI(db)
	for _, path := range []string{"/v1/trails?park=1", "/v1/trails?park=1&cursor=100000"} {
		if w := request(api, "GET", path, ""); w.Code != 200 || w.Body.String() != `{"items":[],"nextCursor":null}` {
			t.Fatal(path, w.Code, w.Body.String())
		}
	}
	// Use only the identifiers assigned to these fixtures.
	var ids []string
	rows, err := admin.Query(ctx, `INSERT INTO ridge.trails(name,city,difficulty,ascent_m,distance_m,description,park,permission,expires,status,advisory,checked_at,points,published_at)
 SELECT '山脊'||i,'杭州',2,12,111,'缓坡','测试车场','PRIVATE-EVIDENCE',(now() AT TIME ZONE 'Asia/Shanghai')::date+1,
 'open','正常',now(),'[[30000000,110000000,3457],[30001000,110000000,null]]'::jsonb,now() FROM generate_series(1,2) i RETURNING id::text`)
	if err != nil {
		t.Fatal(err)
	}
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			t.Fatal(err)
		}
		ids = append(ids, id)
	}
	rows.Close()
	if len(ids) != 2 {
		t.Fatal("rows")
	}
	id := ids[1]
	defer func() {
		if _, err := admin.Exec(ctx, `DELETE FROM ops.park_history WHERE trail IN(SELECT id FROM ridge.trails WHERE park='测试车场'); DELETE FROM ridge.trails WHERE park='测试车场'`); err != nil {
			t.Fatal(err)
		}
	}()
	list := func(path string, n int, hasNext bool) []map[string]any {
		t.Helper()
		w := request(api, "GET", path, "")
		var page feed
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &page) != nil || len(page.Items) != n || (page.Next != nil) != hasNext || strings.Contains(w.Body.String(), "PRIVATE-EVIDENCE") || strings.Contains(w.Body.String(), `"points"`) {
			t.Fatalf("bad list %d %.300s", w.Code, w.Body.String())
		}
		return page.Items
	}
	first := list("/v1/trails?park=1&limit=1", 1, true)
	if first[0]["id"] != id || first[0]["park"] != "测试车场" || first[0]["status"] != "open" || first[0]["samples"] != float64(2) {
		t.Fatal(first)
	}
	list("/v1/trails?park=1&cursor="+id, 1, false)
	list("/v1/trails", 20, true)
	item := request(api, "GET", "/v1/trails/"+id, "")
	if item.Code != 200 || !strings.Contains(item.Body.String(), `"points":[[30000000,110000000,3457],[30001000,110000000,null]]`) || strings.Contains(item.Body.String(), "PRIVATE-EVIDENCE") || !strings.Contains(item.Body.String(), "validUntil") {
		t.Fatal(item.Body.String())
	}
	if _, err := admin.Exec(ctx, `UPDATE ridge.trails SET status='closed',advisory='封闭' WHERE park IS NOT NULL`); err != nil {
		t.Fatal(err)
	}
	if newPage := list("/v1/trails", 20, true); newPage[0]["status"] != "closed" {
		t.Fatal("open cached after closure")
	}
	changed := request(api, "GET", "/v1/trails/"+id, item.Header().Get("ETag"))
	if changed.Code != 200 || !strings.Contains(changed.Body.String(), "封闭") {
		t.Fatal("stale conditional read")
	}
	if _, err := admin.Exec(ctx, `UPDATE ridge.trails SET expires=(now() AT TIME ZONE 'Asia/Shanghai')::date-1 WHERE park IS NOT NULL`); err != nil {
		t.Fatal(err)
	}
	list("/v1/trails?park=1", 0, false)
	if request(api, "GET", "/v1/trails/"+id, "").Code != 404 {
		t.Fatal("expired detail")
	}
}
