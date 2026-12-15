package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"image"
	"image/jpeg"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func testClubJPEG(t *testing.T, side int) []byte {
	t.Helper()
	var b bytes.Buffer
	if err := jpeg.Encode(&b, image.NewGray(image.Rect(0, 0, side, 32)), nil); err != nil {
		t.Fatal(err)
	}
	// Insert a metadata segment to ensure that no input metadata survives.
	exif := []byte("Exif\x00\x00GPS_LOCATION_SHOULD_BE_REMOVED")
	src := []byte{0xff, 0xd8, 0xff, 0xe1, 0, byte(len(exif) + 2)}
	src = append(src, exif...)
	return append(src, b.Bytes()[2:]...)
}

func TestClubImageValidation(t *testing.T) {
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "GET", photoPath, "", ""), 405, nil)
	check(t, req(a, "POST", photoPath, "", `{"action":"get","id":9}`), 401, nil)
	src := testClubJPEG(t, 1200)
	for _, raw := range [][]byte{nil, []byte("not image"), src[:40], append(src, 1), testClubJPEG(t, photoSide+1), make([]byte, photoSize+1)} {
		if _, err := makeClubPhoto(raw); err == nil {
			t.Fatal("invalid image accepted")
		}
	}
	p, err := makeClubPhoto(src)
	if err != nil {
		t.Fatal(err)
	}
	for i, b := range [][]byte{p.jpeg, p.preview} {
		cfg, e := jpeg.DecodeConfig(bytes.NewReader(b))
		if e != nil || cfg.Width != 1200/(i+1) || cfg.Height != 32/(i+1) || bytes.Contains(b, []byte("GPS_LOCATION")) {
			t.Fatal("dimensions or metadata")
		}
	}
	var budget photoLimiter
	now := time.Now()
	for range 6 {
		if !budget.allow("a", now) {
			t.Fatal("quota")
		}
	}
	if budget.allow("a", now) || !budget.allow("b", now) || !budget.allow("a", now.Add(time.Minute)) {
		t.Fatal("rate limit")
	}
}

func TestClubPhotosIsolated(t *testing.T) {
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
	err = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth'
 AND inet_server_addr() IS NULL AND NOT has_schema_privilege('ridge_api','club','USAGE')
 AND NOT has_table_privilege('ridge_auth','club.photos','UPDATE,DELETE')`).Scan(&safe)
	if err != nil || !safe {
		t.Fatal("isolated only", err)
	}
	a := &authAPI{store: store{pool, digest("photo-test")}, slots: make(chan struct{}, 3)}
	one, e := a.store.login(ctx, "13900001911")
	if e != nil {
		t.Fatal(e)
	}
	two, e := a.store.login(ctx, "13900001912")
	if e != nil {
		t.Fatal(e)
	}
	defer func() {
		if _, e := pool.Exec(ctx, "DELETE FROM club.messages WHERE owner=$1", one.Account.ID); e != nil {
			t.Error(e)
		}
	}()
	send := func(s session, in photoRequest) *httptest.ResponseRecorder {
		t.Helper()
		b, e := json.Marshal(in)
		if e != nil {
			t.Fatal(e)
		}
		return req(a, "POST", photoPath, s.Token, string(b))
	}
	upload := photoRequest{Action: "publish", Text: "林间", Client: "08c5b340-3894-4df8-8ee8-24328ec3019e", JPEG: testClubJPEG(t, 800)}
	check(t, send(one, upload), 400, nil)
	upload.Confirmed = true
	bad := upload
	bad.ID = 1
	check(t, send(one, bad), 400, nil)
	bad = upload
	bad.JPEG = []byte("invalid")
	check(t, send(one, bad), 400, nil)
	check(t, req(a, "POST", photoPath, one.Token, strings.Repeat("x", photoBody+1)), 413, nil)
	check(t, req(a, "POST", photoPath, one.Token, `{"action":"get","id":1,"rider":1}`), 400, nil)
	check(t, req(a, "POST", photoPath, one.Token, `{"action":"get","id":1}{}`), 400, nil)
	var post, retry struct{ ID int64 }
	check(t, send(one, upload), 200, &post)
	check(t, send(one, upload), 200, &retry)
	if post.ID == 0 || retry.ID != post.ID {
		t.Fatal("non-idempotent upload")
	}
	bad = upload
	bad.JPEG = testClubJPEG(t, 50)
	check(t, send(one, bad), 404, nil)
	check(t, req(a, "POST", clubPath, one.Token, fmt.Sprintf(`{"action":"publish","clientId":"%s","text":"林间"}`, upload.Client)), 404, nil)
	var feed struct {
		Items  []message
		Parent *message
	}
	check(t, req(a, "POST", clubPath, two.Token, `{"action":"list"}`), 200, &feed)
	if len(feed.Items) != 1 || !feed.Items[0].Photo {
		t.Fatal("missing photo indicator")
	}
	check(t, req(a, "POST", clubPath, two.Token, fmt.Sprintf(`{"action":"list","id":%d}`, post.ID)), 200, &feed)
	if feed.Parent == nil || !feed.Parent.Photo {
		t.Fatal("detail omitted photo")
	}
	get := photoRequest{Action: "get", ID: post.ID}
	for _, thumb := range []bool{false, true} {
		get.Thumb = thumb
		r := send(two, get)
		cfg, e := jpeg.DecodeConfig(bytes.NewReader(r.Body.Bytes()))
		width := 800
		if thumb {
			width = 600
		}
		if r.Code != 200 || e != nil || cfg.Width != width || r.Header().Get("Content-Type") != "image/jpeg" ||
			!strings.Contains(r.Header().Get("Cache-Control"), "no-store") || bytes.Contains(r.Body.Bytes(), []byte("GPS_LOCATION")) {
			t.Fatal("unsafe image delivery")
		}
	}
	act := func(s session, action string) {
		check(t, req(a, "POST", clubPath, s.Token, fmt.Sprintf(`{"action":"%s","id":%d}`, action, post.ID)), 200, nil)
	}
	act(two, "report")
	check(t, send(two, get), 404, nil)
	get.Thumb = false
	check(t, send(two, get), 404, nil)
	check(t, send(one, get), 200, nil)
	act(one, "remove")
	check(t, send(one, get), 404, nil)
	var count int
	if e = pool.QueryRow(ctx, "SELECT count(*) FROM club.photos WHERE message=$1", post.ID).Scan(&count); e != nil || count != 0 {
		t.Fatal("orphan blob")
	}
	// A rejected upload rolls back the post, too.
	_, e = pool.Exec(ctx, `WITH m AS (INSERT INTO club.messages(owner,client_id,body) SELECT $1,gen_random_uuid(),'配额' FROM generate_series(1,64) RETURNING id)
    INSERT INTO club.photos(message,digest,jpeg,preview) SELECT id,decode(repeat('00',32),'hex'),$2,$2 FROM m`, one.Account.ID, upload.JPEG)
	if e != nil {
		t.Fatal(e)
	}
	upload.Client = "08c5b340-3894-4df8-8ee8-24328ec3019f"
	// Previous rows hit the club per-minute limit. Test the quota in an isolated tx.
	tx, e := pool.Begin(ctx)
	if e != nil {
		t.Fatal(e)
	}
	defer tx.Rollback(ctx)
	img, e := makeClubPhoto(upload.JPEG)
	if e != nil || insertClubPhotos(ctx, tx, one.Account.ID, post.ID, []*clubPhoto{img}) != photoQuota {
		t.Fatal("missing photo quota")
	}
}

func TestClubTopicAndCoarseArea(t *testing.T) {
	p := clubRequest{Action: "publish", Client: "08c5b340-3894-4df8-8ee8-24328ec3019e", Text: "后轮漏气", Topic: "求助", Area: "30.1,120.2"}
	if !p.valid() || !(clubRequest{Action: "list", Topic: "求助"}).valid() {
		t.Fatal("valid metadata")
	}
	for _, bad := range []string{"30.12,120.2", "90.1,120.2", "-90.0,180.1", "西湖区某街1号", "30.1,120.2\n"} {
		n := p
		n.Area = bad
		if n.valid() {
			t.Fatal("accepted exact or invalid area")
		}
	}
	for _, bad := range []clubRequest{
		{Action: "list", Topic: "任意"},
		{Action: "list", ID: 1, Topic: "求助"},
		{Action: "list", Area: p.Area},
		{Action: "like", ID: 1, Topic: p.Topic},
		{Action: "publish", ID: 3, Text: p.Text, Client: p.Client, Area: p.Area},
		{Action: "publish", ID: 3, Text: p.Text, Client: p.Client, Topic: p.Topic},
		{Action: "publish", ID: 3, Text: strings.Repeat("路", 601), Client: p.Client},
	} {
		if bad.valid() {
			t.Fatal("invalid metadata ignored")
		}
	}
}

func TestClubMultiplePhotosAndFilter(t *testing.T) {
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("isolated only")
	}
	ctx := t.Context()
	pool, e := openDatabase(ctx, dsn)
	if e != nil {
		t.Fatal(e)
	}
	defer pool.Close()
	var ok bool
	if e = pool.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth' AND inet_server_addr() IS NULL`).Scan(&ok); e != nil || !ok {
		t.Fatal("isolated only")
	}
	api := &authAPI{store: store{pool, digest("photo-collection")}, slots: make(chan struct{}, 4)}
	first, e := api.store.login(ctx, "13900001915")
	if e != nil {
		t.Fatal(e)
	}
	second, e := api.store.login(ctx, "13900001916")
	if e != nil {
		t.Fatal(e)
	}
	defer func() {
		if _, e := pool.Exec(ctx, "DELETE FROM club.messages WHERE owner=$1", first.Account.ID); e != nil {
			t.Error(e)
		}
	}()
	submit := func(p photoRequest, status int) int64 {
		t.Helper()
		body, e := json.Marshal(p)
		if e != nil {
			t.Fatal(e)
		}
		var got struct{ ID int64 }
		dst := any(nil)
		if status == 200 {
			dst = &got
		}
		check(t, req(api, "POST", photoPath, first.Token, string(body)), status, dst)
		return got.ID
	}
	upload := photoRequest{Action: "publish", Client: "08c5b340-3894-4df8-8ee8-24328ec30199", Confirmed: true, Text: strings.Repeat("山", 1700), Topic: "求助", Area: "-30.1,120.2", JPEG: testClubJPEG(t, 1200)}
	for i := 0; i < 8; i++ {
		upload.Extra = append(upload.Extra, testClubJPEG(t, 100+i))
	}
	bad := upload
	bad.Extra = append(bad.Extra, upload.JPEG)
	submit(bad, 400)
	bad = upload
	bad.Area = "-30.123,120.2"
	submit(bad, 400)
	bad = upload
	bad.Extra = [][]byte{[]byte("bad image")}
	submit(bad, 400)
	id := submit(upload, 200)
	if id == 0 || id != submit(upload, 200) {
		t.Fatal("retry did not preserve id")
	}
	bad = upload
	bad.Topic = "约骑"
	submit(bad, 404)
	bad = upload
	bad.Area = ""
	submit(bad, 404)
	bad = upload
	bad.Extra = upload.Extra[1:]
	submit(bad, 404)
	filter := func(topic string) []message {
		t.Helper()
		var out struct{ Items []message }
		check(t, req(api, "POST", clubPath, second.Token, fmt.Sprintf(`{"action":"list","topic":"%s"}`, topic)), 200, &out)
		return out.Items
	}
	feed := filter("求助")
	if len(feed) != 1 || feed[0].Photos != 9 || feed[0].Area != upload.Area || feed[0].Topic != "求助" || len(filter("路况")) != 0 {
		t.Fatal("feed metadata")
	}
	for i := 0; i <= 9; i++ {
		fetch := fmt.Sprintf(`{"action":"get","id":%d,"position":%d}`, id, i)
		rr := req(api, "POST", photoPath, second.Token, fetch)
		if i == 9 {
			check(t, rr, 400, nil)
			continue
		}
		cfg, e := jpeg.DecodeConfig(bytes.NewReader(rr.Body.Bytes()))
		want := 99 + i
		if i == 0 {
			want = 1200
		}
		if e != nil || cfg.Width != want || bytes.Contains(rr.Body.Bytes(), []byte("GPS_LOCATION")) {
			t.Fatal("wrong photo order or metadata")
		}
	}
	check(t, req(api, "POST", clubPath, second.Token, fmt.Sprintf(`{"action":"report","id":%d}`, id)), 200, nil)
	if len(filter("求助")) != 0 {
		t.Fatal("reported post visible")
	}
	check(t, req(api, "POST", photoPath, second.Token, fmt.Sprintf(`{"action":"get","id":%d,"position":8}`, id)), 404, nil)
}
