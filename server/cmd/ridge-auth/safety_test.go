package main

import (
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"os"
	"strings"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"
)

// A distinct disposable DB ensures these fake challenges never consume
// the quota tested by TestIsolatedSMS or alter any shared account fixture.
type safetyFixture struct {
	t   *testing.T
	api *authAPI
	db  *pgxpool.Pool
}

func newSafety(t *testing.T) safetyFixture {
	t.Helper()
	dsn := os.Getenv("RIDGE_SAFETY_TEST_DSN")
	if dsn == "" {
		t.Skip("use tests/isolated.sh")
	}
	db, err := openDatabase(t.Context(), dsn)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(db.Close)
	pool, err := openDatabase(t.Context(), dsn+" options='-c role=ridge_auth'")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)
	var safe bool
	if e := pool.QueryRow(t.Context(), `SELECT current_database()='ridge_safety' AND current_user='ridge_auth'
 AND inet_server_addr() IS NULL AND NOT has_table_privilege('ridge_auth','auth.accounts','DELETE')
 AND NOT has_table_privilege('ridge_auth','auth.close_tickets','SELECT')
 AND NOT has_function_privilege('ridge_api','auth.close_account(bytea,bytea)','EXECUTE')`).Scan(&safe); e != nil || !safe {
		t.Fatal("isolated database and limited auth role required", e)
	}
	return safetyFixture{t, &authAPI{store: store{pool, digest("account test only")}, sms: &fakeSMS{}, provider: &fakeProvider{}, slots: make(chan struct{}, 5)}, db}
}
func (f safetyFixture) login(phone string) session {
	f.t.Helper()
	s, e := f.api.store.login(f.t.Context(), phone)
	if e != nil {
		f.t.Fatal(e)
	}
	return s
}
func (f safetyFixture) post(path, token, body string, status int, dst any) {
	f.t.Helper()
	check(f.t, req(f.api, "POST", path, token, body), status, dst)
}
func (f safetyFixture) exec(q string, args ...any) {
	f.t.Helper()
	if _, e := f.db.Exec(f.t.Context(), q, args...); e != nil {
		f.t.Fatal(e)
	}
}
func (f safetyFixture) assert(q string, args ...any) {
	f.t.Helper()
	var ok bool
	if e := f.db.QueryRow(f.t.Context(), q, args...).Scan(&ok); e != nil || !ok {
		f.t.Fatal("failed database assertion", q, e)
	}
}
func (f safetyFixture) close(token, body string, status int) string {
	f.t.Helper()
	var result struct {
		FlowID, Ticket, LastFour string
		Deleted                  bool
		ExpiresIn                int
	}
	f.post(closeAccountPath, token, body, status, &result)
	if status != 200 {
		return ""
	}
	if result.Deleted {
		return "ok"
	}
	if validOpaque(result.FlowID) {
		return result.FlowID
	}
	if !validOpaque(result.Ticket) || len(result.LastFour) != 4 || result.ExpiresIn != 300 {
		f.t.Fatal("invalid ticket response")
	}
	return result.Ticket
}
func closeConfirm(ticket string) string {
	return fmt.Sprintf(`{"action":"confirm","ticket":%q,"confirm":"注销账号"}`, ticket)
}
func closeCarrier(flow, proof string) string {
	return fmt.Sprintf(`{"action":"carrier/verify","flowId":%q,"verifyToken":%q}`, flow, proof)
}
func closeSMS(flow, phone string) string {
	return fmt.Sprintf(`{"action":"verify","phone":%q,"flowId":%q,"code":"012345"}`, phone, flow)
}

func TestSafetyPublicPage(t *testing.T) {
	api := &authAPI{slots: make(chan struct{}, 1)}
	w := req(api, "GET", closePagePath, "", "")
	check(t, w, 200, nil)
	if !strings.Contains(w.Header().Get("Content-Security-Policy"), "frame-ancestors 'none'") ||
		strings.Contains(w.Body.String(), "__NONCE__") || !strings.Contains(w.Body.String(), closeAccountPath) || !strings.Contains(w.Body.String(), "注销账号") {
		t.Fatal("invalid public page")
	}
	r := httptest.NewRequest("POST", closeAccountPath, strings.NewReader("{}"))
	r.Header.Set("Origin", "https://other.invalid")
	r.Header.Set("X-Ridge-Peer", "192.0.2.10")
	w = httptest.NewRecorder()
	api.ServeHTTP(w, r)
	check(t, w, 403, nil)
	check(t, req(api, "POST", closeAccountPath, "", `{"action":"carrier/start"}`), 400, nil)
	check(t, req(api, "POST", closeAccountPath, "", `{"action":"send","account":"other"}`), 400, nil)
}
func TestSafetyCarrierSessionAndCascades(t *testing.T) {
	f := newSafety(t)
	one := f.login("13800001234")
	second := f.login("13800001234")
	other := f.login("13800001235")
	const start = `{"action":"carrier/start"}`
	wrong := f.close(other.Token, start, 200)
	f.close(other.Token, closeCarrier(wrong, "wrong-number"), 403)
	flow := f.close(one.Token, start, 200)
	f.post(verifyPath, "", fmt.Sprintf(`{"flowId":%q,"verifyToken":"for-login"}`, flow), 401, nil)
	f.close(second.Token, closeCarrier(flow, "second-device"), 401)
	ticket := f.close(one.Token, closeCarrier(flow, "fresh"), 200)
	f.close(one.Token, closeCarrier(flow, "duplicate"), 401)
	f.close("", closeConfirm(ticket), 401)
	f.close(second.Token, closeConfirm(ticket), 401)
	f.close(other.Token, closeConfirm(ticket), 401)
	f.close(one.Token, strings.Replace(closeConfirm(ticket), "注销账号", "确认", 1), 400)
	f.exec("UPDATE auth.close_tickets SET expires_at=now() WHERE rider=$1", one.Account.ID)
	f.close(one.Token, closeConfirm(ticket), 401)
	flow = f.close(one.Token, start, 200)
	ticket = f.close(one.Token, closeCarrier(flow, "renewed"), 200)
	f.exec(`INSERT INTO teams.directory(creator,request_id,name,city,intro) VALUES
 ($1,gen_random_uuid(),'独行','京',''),($1,gen_random_uuid(),'结伴','京','')`, one.Account.ID)
	f.exec(`INSERT INTO teams.members(team,rider) SELECT id,$1 FROM teams.directory WHERE creator=$1`, one.Account.ID)
	f.exec(`INSERT INTO teams.members(team,rider) SELECT id,$1 FROM teams.directory WHERE name='结伴'`, other.Account.ID)
	f.exec(`INSERT INTO rides_private.tracks(rider,started_ms,distance_mm,samples,packet,checksum)
 SELECT id,10,234,2,repeat('a',66)::bytea,sha256(repeat('a',66)::bytea) FROM auth.accounts WHERE id IN ($1,$2)`, one.Account.ID, other.Account.ID)
	f.exec(`INSERT INTO club.blocks(viewer,hidden) VALUES($1,$2)`, one.Account.ID, other.Account.ID)
	f.exec(`INSERT INTO ops.activity(account_id) VALUES($1) ON CONFLICT DO NOTHING`, one.Account.ID)
	f.post(profilePath, one.Token, `{"action":"save","nickname":"山坡","confirmed":true}`, 200, nil)
	raw, _ := json.Marshal(photoRequest{Action: "publish", Client: "40e26e15-2623-4434-87b6-efa078f43961", Text: "照片", Confirmed: true, JPEG: testClubJPEG(t, 64)})
	var p struct{ ID int64 }
	f.post(photoPath, one.Token, string(raw), 200, &p)
	f.assert(`SELECT EXISTS(SELECT FROM club.photos WHERE message=$1)`, p.ID)
	if f.close(one.Token, closeConfirm(ticket), 200) != "ok" {
		t.Fatal("missing deletion acknowledgement")
	}
	f.close(one.Token, closeConfirm(ticket), 401)
	check(t, req(f.api, "GET", mePath, second.Token, ""), 401, nil)
	check(t, req(f.api, "GET", mePath, other.Token, ""), 200, nil)
	f.assert(`SELECT NOT EXISTS(SELECT FROM auth.accounts WHERE id=$1)
 AND NOT EXISTS(SELECT FROM auth.sessions WHERE account_id=$1)
 AND NOT EXISTS(SELECT FROM auth.close_tickets WHERE rider=$1)
 AND NOT EXISTS(SELECT FROM club.profiles WHERE owner=$1)
 AND NOT EXISTS(SELECT FROM club.messages WHERE owner=$1)
 AND NOT EXISTS(SELECT FROM club.photos WHERE message=$3)
 AND NOT EXISTS(SELECT FROM club.blocks WHERE viewer=$1 OR hidden=$1)
 AND NOT EXISTS(SELECT FROM ops.activity WHERE account_id=$1)
 AND NOT EXISTS(SELECT FROM rides_private.tracks WHERE rider=$1)
 AND EXISTS(SELECT FROM rides_private.tracks WHERE rider=$2)
 AND NOT EXISTS(SELECT FROM teams.directory WHERE name='独行')
 AND EXISTS(SELECT FROM teams.directory d JOIN teams.members m ON m.team=d.id WHERE d.name='结伴' AND m.rider=$2)`, one.Account.ID, other.Account.ID, p.ID)
}
func TestSafetySMSWeb(t *testing.T) {
	f := newSafety(t)
	const phone = "13900006522"
	s := f.login(phone)
	flow := f.close("", `{"action":"send","phone":"13900006522"}`, 200)
	f.post(checkPath, "", fmt.Sprintf(`{"phone":%q,"flowId":%q,"code":"012345"}`, phone, flow), 401, nil)
	f.close(s.Token, closeSMS(flow, phone), 401)
	ticket := f.close("", closeSMS(flow, phone), 200)
	f.close("", closeSMS(flow, phone), 401)
	f.close(s.Token, closeConfirm(ticket), 401)
	if f.close("", closeConfirm(ticket), 200) != "ok" {
		t.Fatal("no deletion acknowledgement")
	}
	f.close("", closeConfirm(ticket), 401)
	check(t, req(f.api, "GET", mePath, s.Token, ""), 401, nil)
	f.assert(`SELECT EXISTS(SELECT FROM auth.sms_flows WHERE digest=$1 AND closed AND closure_target IS NULL)
 AND NOT EXISTS(SELECT FROM auth.accounts WHERE id=$2)`, digest(flow), s.Account.ID)
}
func TestSafetySMSPurposeAndNumber(t *testing.T) {
	f := newSafety(t)
	const phone = "13900006523"
	unknown := f.close("", `{"action":"send","phone":"13900006524"}`, 200)
	f.close("", closeSMS(unknown, "13900006524"), 403)
	f.assert(`SELECT NOT EXISTS(SELECT FROM auth.accounts WHERE phone_key=$1)`, f.api.store.key("phone/v1/+8613900006524"))
	s, other := f.login(phone), f.login("13900006525")
	wrong := f.close(s.Token, `{"action":"send","phone":"13900006525"}`, 200)
	f.close(s.Token, closeSMS(wrong, "13900006525"), 403)
	check(t, req(f.api, "GET", mePath, other.Token, ""), 200, nil)
	flow := f.close(s.Token, `{"action":"send","phone":"13900006523"}`, 200)
	f.close("", closeSMS(flow, phone), 401)
	ticket := f.close(s.Token, closeSMS(flow, phone), 200)
	if err := f.api.store.logout(t.Context(), s.Token); err != nil {
		t.Fatal(err)
	}
	f.close(s.Token, closeConfirm(ticket), 401)
	f.assert(`SELECT NOT EXISTS(SELECT FROM auth.close_tickets WHERE rider=$1)
 AND EXISTS(SELECT FROM auth.accounts WHERE id=$1)`, s.Account.ID)
}

func TestSafetyBlocksAcrossSurfaces(t *testing.T) {
	f := newSafety(t)
	one, two, other := f.login("13900006527"), f.login("13900006528"), f.login("13900006529")
	f.post(profilePath, two.Token, `{"action":"save","nickname":"骑过湖边","confirmed":true}`, 200, nil)
	var p1, p2, p3, reply struct{ ID int64 }
	raw, _ := json.Marshal(photoRequest{Action: "publish", Client: "40e26e15-2623-4434-87b6-efa078f43971", Text: "上山", Confirmed: true, JPEG: testClubJPEG(t, 64)})
	f.post(photoPath, two.Token, string(raw), 200, &p2)
	f.post(clubPath, one.Token, `{"action":"publish","text":"骑行","clientId":"40e26e15-2623-4434-87b6-efa078f43972"}`, 200, &p1)
	f.post(clubPath, other.Token, `{"action":"publish","text":"路况","clientId":"40e26e15-2623-4434-87b6-efa078f43973"}`, 200, &p3)
	f.post(clubPath, two.Token, fmt.Sprintf(`{"action":"publish","id":%d,"text":"明天去","clientId":"40e26e15-2623-4434-87b6-efa078f43974"}`, p1.ID), 200, &reply)
	f.post(clubPath, two.Token, fmt.Sprintf(`{"action":"like","id":%d}`, p1.ID), 200, nil)
	var inbox clubInboxPage
	f.post(clubPath, one.Token, `{"action":"inbox"}`, 200, &inbox)
	if len(inbox.Items) != 1 || inbox.Items[0].Likes != 1 || inbox.Items[0].Replies != 1 {
		t.Fatal("missing interactions before block")
	}
	block := func(message int64) string { return fmt.Sprintf(`{"action":"block","message":%d}`, message) }
	f.post(blocksPath, "", block(reply.ID), 401, nil)
	f.post(blocksPath, one.Token, block(p1.ID), 404, nil)
	f.post(blocksPath, one.Token, block(reply.ID), 200, nil)
	f.post(blocksPath, one.Token, block(p2.ID), 200, nil)
	var list struct {
		Items  []blockItem
		Before int64
	}
	w := req(f.api, "POST", blocksPath, one.Token, `{"action":"list"}`)
	check(t, w, 200, &list)
	if len(list.Items) != 1 || list.Items[0].Name != "骑过湖边" || list.Before != 0 || strings.Contains(w.Body.String(), two.Account.ID) {
		t.Fatal("block list not private or not idempotent")
	}
	undo := fmt.Sprintf(`{"action":"unblock","id":%d}`, list.Items[0].ID)
	f.post(blocksPath, other.Token, undo, 200, nil)
	f.post(clubPath, one.Token, `{"action":"inbox"}`, 200, &inbox)
	if len(inbox.Items) != 0 {
		t.Fatal("blocked interactions in inbox")
	}
	for _, pair := range []struct {
		token string
		id    int64
	}{{one.Token, p2.ID}, {two.Token, p1.ID}} {
		var feed struct {
			Items  []message
			Parent *message
		}
		f.post(clubPath, pair.token, `{"action":"list"}`, 200, &feed)
		visibleThird := false
		for _, m := range feed.Items {
			if m.ID == pair.id {
				t.Fatal("blocked rider still visible")
			}
			if m.ID == p3.ID {
				visibleThird = true
			}
			if m.ID == p1.ID && (m.Likes != 0 || m.Replies != 0) {
				t.Fatal("blocked interaction totals still visible")
			}
		}
		if !visibleThird {
			t.Fatal("unrelated rider hidden")
		}
		f.post(clubPath, pair.token, fmt.Sprintf(`{"action":"list","id":%d}`, pair.id), 200, &feed)
		if feed.Parent != nil || len(feed.Items) != 0 {
			t.Fatal("thread still visible")
		}
		f.post(profilePath, pair.token, fmt.Sprintf(`{"action":"get","message":%d}`, pair.id), 404, nil)
		f.post(clubPath, pair.token, fmt.Sprintf(`{"action":"publish","id":%d,"text":"留言","clientId":"40e26e15-2623-4434-87b6-efa078f43975"}`, pair.id), 404, nil)
	}
	photo := fmt.Sprintf(`{"action":"get","id":%d}`, p2.ID)
	f.post(photoPath, one.Token, photo, 404, nil)
	f.post(photoPath, other.Token, photo, 200, nil)
	f.post(blocksPath, one.Token, undo, 200, nil)
	f.post(blocksPath, one.Token, `{"action":"list"}`, 200, &list)
	if len(list.Items) != 0 {
		t.Fatal("unblock failed")
	}
	f.post(photoPath, one.Token, photo, 200, nil)
	f.post(profilePath, one.Token, fmt.Sprintf(`{"action":"get","message":%d}`, p2.ID), 200, nil)
	f.post(clubPath, one.Token, `{"action":"inbox"}`, 200, &inbox)
	if len(inbox.Items) != 1 {
		t.Fatal("messages did not return on unblock")
	}
}

// Exercise the real mobile endpoints while the console moderation policy is
// in effect. A user who did not file the report must still lose visibility.
func TestSafetyHiddenPostEndpoints(t *testing.T) {
	f := newSafety(t)
	owner, reader, reporter := f.login("13900006530"), f.login("13900006531"), f.login("13900006532")
	raw, _ := json.Marshal(photoRequest{Action: "publish", Client: "40e26e15-2623-4434-87b6-efa078f43976", Text: "山道", Confirmed: true, JPEG: testClubJPEG(t, 64)})
	var post, reply struct{ ID int64 }
	f.post(photoPath, owner.Token, string(raw), 200, &post)
	f.post(clubPath, reader.Token, fmt.Sprintf(`{"action":"publish","id":%d,"text":"几点","clientId":"40e26e15-2623-4434-87b6-efa078f43977"}`, post.ID), 200, &reply)
	f.post(clubPath, owner.Token, fmt.Sprintf(`{"action":"like","id":%d}`, reply.ID), 200, nil)
	photo := fmt.Sprintf(`{"action":"get","id":%d}`, post.ID)
	profile := fmt.Sprintf(`{"action":"get","message":%d}`, reply.ID)
	thread := fmt.Sprintf(`{"action":"list","id":%d}`, post.ID)
	inbox := func(s session, visible bool) {
		t.Helper()
		var p clubInboxPage
		f.post(clubPath, s.Token, `{"action":"inbox"}`, 200, &p)
		if (len(p.Items) == 1) != visible || len(p.Items) > 1 {
			t.Fatal("unexpected notifications")
		}
	}
	f.post(photoPath, reader.Token, photo, 200, nil)
	f.post(profilePath, owner.Token, profile, 200, nil)
	inbox(owner, true)
	inbox(reader, true)
	f.post(clubPath, reporter.Token, fmt.Sprintf(`{"action":"report","id":%d}`, post.ID), 200, nil)
	f.assert(`SELECT ops.moderate($1,'hide',1)`, post.ID)
	var feed struct {
		Items  []message
		Parent *message
	}
	f.post(clubPath, reader.Token, thread, 200, &feed)
	if feed.Parent != nil || len(feed.Items) > 0 {
		t.Fatal("hidden thread still visible")
	}
	f.post(photoPath, reader.Token, photo, 404, nil)
	f.post(profilePath, owner.Token, profile, 404, nil)
	f.post(clubPath, reader.Token, fmt.Sprintf(`{"action":"publish","id":%d,"text":"再问","clientId":"40e26e15-2623-4434-87b6-efa078f43978"}`, post.ID), 404, nil)
	f.post(blocksPath, reader.Token, fmt.Sprintf(`{"action":"block","message":%d}`, post.ID), 404, nil)
	inbox(owner, false)
	inbox(reader, false)
	f.assert(`SELECT ops.moderate($1,'restore',1)`, post.ID)
	f.post(photoPath, reader.Token, photo, 200, nil)
	f.post(profilePath, owner.Token, profile, 200, nil)
	f.post(clubPath, reader.Token, thread, 200, &feed)
	if feed.Parent == nil || len(feed.Items) != 1 {
		t.Fatal("restored thread not visible")
	}
	inbox(owner, true)
	inbox(reader, true)
}

func TestSafetySingleUseAndReregistration(t *testing.T) {
	f := newSafety(t)
	const phone = "13900006533"
	old := f.login(phone)
	flow := f.close("", `{"action":"send","phone":"13900006533"}`, 200)
	ticket := f.close("", closeSMS(flow, phone), 200)
	responses := make(chan int, 2)
	start := make(chan struct{})
	for range 2 {
		go func() {
			<-start
			responses <- req(f.api, "POST", closeAccountPath, "", closeConfirm(ticket)).Code
		}()
	}
	close(start)
	first, second := <-responses, <-responses
	if !(first == 200 && second == 401 || first == 401 && second == 200) {
		t.Fatal("expected a single successful confirmation", first, second)
	}
	newer := f.login(phone)
	if old.Account.ID == newer.Account.ID {
		t.Fatal("reused deleted account")
	}
	f.close("", closeConfirm(ticket), 401)
	check(t, req(f.api, "GET", mePath, newer.Token, ""), 200, nil)
	// Sending a new code remains throttled after deleting and registering again.
	f.close("", `{"action":"send","phone":"13900006533"}`, 429)
}
