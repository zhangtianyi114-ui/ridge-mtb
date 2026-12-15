package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"image/jpeg"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
)

func TestRiderProfileValidation(t *testing.T) {
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "GET", profilePath, "", ""), 405, nil)
	check(t, req(a, "POST", profilePath, "", `{"action":"get"}`), 401, nil)
	valid := profileRequest{Action: "save", Nickname: "山野 🚵", Bio: strings.Repeat("林", 100), Confirmed: true}
	if !valid.valid() {
		t.Fatal("valid input")
	}
	for _, name := range []string{"", strings.Repeat("🚵", 21), "山\n地", "\u202E误导", "\u200B", "\u0000", "\u2067车"} {
		v := valid
		v.Nickname = name
		if v.valid() {
			t.Fatal("invalid name")
		}
	}
	for _, bad := range []profileRequest{
		{Action: "save", Nickname: "车"}, {Action: "save", Nickname: "车", Confirmed: true, Message: 2},
		{Action: "get", Message: -1}, {Action: "summary", Message: 1}, {Action: "edit", Before: 1}, {Action: "get", Cover: []byte{1}},
		{Action: "save", Nickname: "车", Confirmed: true, RemoveAvatar: true, Avatar: []byte{1}},
	} {
		if bad.valid() {
			t.Fatal("invalid action")
		}
	}
	for _, avatar := range []bool{false, true} {
		src := testClubJPEG(t, 64)
		if avatar {
			src = testClubJPEG(t, 32)
		}
		img, thumb, err := cleanProfileImage(src, avatar)
		if err != nil || bytes.Contains(img, []byte("GPS_LOCATION")) || (thumb != nil) != avatar || len(thumb) > thumbLimit {
			t.Fatal("image metadata", err)
		}
		if _, err = jpeg.Decode(bytes.NewReader(img)); err != nil {
			t.Fatal(err)
		}
		for _, bad := range [][]byte{src[:30], testClubJPEG(t, 400), append(src, 1), make([]byte, coverLimit+1)} {
			if _, _, err := cleanProfileImage(bad, avatar); err == nil {
				t.Fatal("invalid image accepted")
			}
		}
	}
}

func TestRiderProfilesIsolated(t *testing.T) {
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
        AND NOT has_column_privilege('ridge_auth','club.profiles','owner','UPDATE')`).Scan(&safe)
	if err != nil || !safe {
		t.Fatal("requires isolated database", err)
	}
	a := &authAPI{store: store{pool, digest("profile-test")}, slots: make(chan struct{}, 3)}
	login := func(phone string) session {
		s, err := a.store.login(ctx, phone)
		if err != nil {
			t.Fatal(err)
		}
		return s
	}
	one, second, other := login("13900002911"), login("13900002911"), login("13900002912")
	defer func() {
		if _, e := pool.Exec(ctx, "DELETE FROM club.messages WHERE owner=$1 OR owner=$2", one.Account.ID, other.Account.ID); e != nil {
			t.Error(e)
		}
	}()
	send := func(s session, in profileRequest) *httptest.ResponseRecorder {
		t.Helper()
		raw, e := json.Marshal(in)
		if e != nil {
			t.Fatal(e)
		}
		return req(a, "POST", profilePath, s.Token, string(raw))
	}
	check(t, req(a, "POST", profilePath, second.Token, strings.Repeat("x", profileBody+1)), 413, nil)
	check(t, req(a, "POST", profilePath, other.Token, `{"action":"edit","owner":"forbidden"}`), 400, nil)
	check(t, req(a, "POST", profilePath, other.Token, `{"action":"summary"}{}`), 400, nil)
	var original riderProfile
	check(t, send(one, profileRequest{Action: "edit"}), 200, &original)
	if original.Nickname != a.store.clubName(one.Account.ID) || original.Revision != 0 || !original.Mine {
		t.Fatal("default profile")
	}
	in := profileRequest{Action: "save", Nickname: "青山", Bio: "骑过湖边", Avatar: testClubJPEG(t, 32), Cover: testClubJPEG(t, 64)}
	check(t, send(one, in), 400, nil)
	in.Confirmed = true
	check(t, send(one, in), 200, nil)
	check(t, send(second, in), 409, nil)
	var summary riderProfile
	check(t, send(second, profileRequest{Action: "summary"}), 200, &summary)
	if summary.Revision != 1 || len(summary.Avatar) == 0 || summary.Cover != nil || summary.Bio != in.Bio {
		t.Fatal("mobile summary")
	}
	var post, comment struct{ ID int64 }
	check(t, req(a, "POST", clubPath, one.Token, `{"action":"publish","clientId":"40e26e15-2623-4434-87b6-efa078f43961","text":"山路见"}`), 200, &post)
	check(t, req(a, "POST", clubPath, other.Token, fmt.Sprintf(`{"action":"publish","id":%d,"clientId":"40e26e15-2623-4434-87b6-efa078f43962","text":"好呀"}`, post.ID)), 200, &comment)
	var feed struct{ Parent *message }
	check(t, req(a, "POST", clubPath, other.Token, fmt.Sprintf(`{"action":"list","id":%d}`, post.ID)), 200, &feed)
	if feed.Parent == nil || feed.Parent.Name != in.Nickname || !bytes.Equal(feed.Parent.Avatar, summary.Avatar) {
		t.Fatal("community byline")
	}
	get := profileRequest{Action: "get", Message: post.ID}
	response := send(other, get)
	var view riderProfile
	check(t, response, 200, &view)
	if view.Revision != 0 || view.Mine || view.Nickname != in.Nickname || view.Bio != in.Bio || len(view.Cover) == 0 ||
		len(view.Avatar) == 0 || len(view.Posts) != 1 || view.Posts[0].Text != "山路见" ||
		bytes.Contains(view.Avatar, []byte("GPS_LOCATION")) || bytes.Contains(view.Cover, []byte("GPS_LOCATION")) {
		t.Fatal("visible fields")
	}
	for _, private := range []string{one.Account.ID, second.Token, "lastFour", "phone", "revision", "owner", "expiresAt"} {
		if strings.Contains(response.Body.String(), private) {
			t.Fatal("private fields")
		}
	}
	check(t, send(one, profileRequest{Action: "get", Message: comment.ID}), 200, nil)
	edit := profileRequest{Action: "save", Confirmed: true, Revision: 1, Nickname: "青山骑行"}
	check(t, send(other, edit), 409, nil)
	check(t, send(second, edit), 200, nil)
	check(t, send(one, edit), 409, nil)
	var updated riderProfile
	check(t, send(one, profileRequest{Action: "edit"}), 200, &updated)
	if updated.Revision != 2 || !bytes.Equal(updated.Avatar, view.Avatar) || !bytes.Equal(updated.Cover, view.Cover) {
		t.Fatal("unmodified photos")
	}
	edit.RemoveAvatar = true
	edit.RemoveCover = true
	edit.Revision = 2
	check(t, send(one, edit), 200, nil)
	var cleared riderProfile
	check(t, send(other, get), 200, &cleared)
	if cleared.Avatar != nil || cleared.Cover != nil || cleared.Nickname != edit.Nickname {
		t.Fatal("cleared photos")
	}
	check(t, req(a, "POST", clubPath, other.Token, fmt.Sprintf(`{"action":"report","id":%d}`, post.ID)), 200, nil)
	check(t, send(other, get), 404, nil)
	check(t, send(other, profileRequest{Action: "get", Message: comment.ID}), 404, nil)
	check(t, send(one, get), 200, nil)
	check(t, req(a, "POST", clubPath, one.Token, fmt.Sprintf(`{"action":"remove","id":%d}`, post.ID)), 200, nil)
	check(t, send(one, get), 404, nil)
	if _, err = pool.Exec(ctx, `INSERT INTO club.messages(owner,client_id,body) SELECT $1,gen_random_uuid(),'骑行' FROM generate_series(1,16)`, one.Account.ID); err != nil {
		t.Fatal(err)
	}
	var first, last riderProfile
	check(t, send(second, profileRequest{Action: "get"}), 200, &first)
	if first.Before == 0 || len(first.Posts) != 15 {
		t.Fatal("pagination")
	}
	check(t, send(second, profileRequest{Action: "get", Before: first.Before}), 200, &last)
	if last.Before != 0 || len(last.Posts) != 1 || last.Posts[0].ID >= first.Before {
		t.Fatal("last page")
	}
	if err := a.store.logout(ctx, one.Token); err != nil {
		t.Fatal(err)
	}
	check(t, send(one, profileRequest{Action: "get"}), 401, nil)
}
