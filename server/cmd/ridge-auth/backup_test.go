package main

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"strings"
	"testing"
)

func backupFixture(id int64, n int) backupRequest {
	p := make([]byte, 24+21*n)
	copy(p, "RGT1")
	be := binary.BigEndian
	be.PutUint64(p[4:], uint64(id))
	be.PutUint64(p[12:], 12500)
	be.PutUint32(p[20:], uint32(n))
	for i := 0; i < n; i++ {
		r := p[24+21*i:]
		be.PutUint32(r, uint32(302000000+i))
		be.PutUint32(r[4:], 1201800000)
		be.PutUint32(r[8:], 0x80000000)
		be.PutUint64(r[12:], uint64(id+int64(i)*1000))
		if i == 0 || i == 3 {
			r[20] = 1
		}
	}
	return backupRequest{Action: "put", Packet: p, Checksum: fmt.Sprintf("%x", digest(string(p))), Consent: true}
}
func TestBackupWire(t *testing.T) {
	if backupFixture(1760000000000, 4).Checksum != "d0c3982c2eac67f0d11186a51708fa635a83fb9442faf0a230c5dd71b3b554b6" {
		t.Fatal("client fixture mismatch")
	}
	for _, size := range []int{0, 1, 2, 50000, 50001} {
		in := backupFixture(1760000000000, size)
		m, ok := parseBackup(in.Packet)
		if ok != (size >= 2 && size <= 50000) || ok && (m.Samples != size || m.Hash != in.Checksum || m.Distance != 12500) {
			t.Fatal(size)
		}
	}
	for _, i := range []int{0, 4, 12, 20, 24, 28, 32, 36, 44} {
		p := backupFixture(1760000000000, 2).Packet
		p[i] = 0x7f
		if _, ok := parseBackup(p); ok {
			t.Fatal(i)
		}
	}
	a := &authAPI{slots: make(chan struct{}, 1)}
	check(t, req(a, "POST", backupPath, "", `{"action":"list"}`), 401, nil)
	check(t, req(a, "GET", backupPath, "", ""), 405, nil)
}
func TestBackupPrivateRoundtrip(t *testing.T) {
	dsn := os.Getenv("RIDGE_AUTH_TEST_DSN")
	if dsn == "" {
		t.Skip("isolated database only")
	}
	ctx := t.Context()
	db, err := openDatabase(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	var ok bool
	if err = db.QueryRow(ctx, `SELECT current_database()='ridge_local' AND current_user='ridge_auth' AND inet_server_addr() IS NULL AND NOT has_schema_privilege('ridge_api','rides_private','USAGE')`).Scan(&ok); err != nil || !ok {
		t.Fatal("isolated test required")
	}
	a := &authAPI{store: store{db, digest("backup-test")}, slots: make(chan struct{}, 4)}
	login := func(number string) string {
		v, err := a.store.login(ctx, number)
		if err != nil {
			t.Fatal(err)
		}
		return v.Token
	}
	one, second, stranger := login("13900007201"), login("13900007201"), login("13900007202")
	post := func(who string, in backupRequest, status int, dst any) {
		t.Helper()
		body, err := json.Marshal(in)
		if err != nil {
			t.Fatal(err)
		}
		w := req(a, "POST", backupPath, who, string(body))
		if in.Action != "get" && strings.Contains(w.Body.String(), "packet") {
			t.Fatal("unexpected packet")
		}
		check(t, w, status, dst)
	}
	in := backupFixture(1760000000000, 1200)
	in.Consent = false
	post(one, in, 400, nil)
	in.Consent = true
	in.Packet[27]++
	post(one, in, 400, nil)
	in.Packet[27]--
	check(t, req(a, "POST", backupPath, one, `{"action":"list","rider":"someone"}`), 400, nil)
	check(t, req(a, "POST", backupPath, one, strings.Repeat(" ", backupBody+1)), 413, nil)
	var saved, again backupInfo
	post(one, in, 200, &saved)
	post(second, in, 200, &again)
	if saved != again || !clientID.MatchString(saved.ID) || saved.Hash != in.Checksum {
		t.Fatal("retry changed backup")
	}
	var page struct{ Items []backupInfo }
	post(stranger, backupRequest{Action: "list"}, 200, &page)
	if len(page.Items) != 0 {
		t.Fatal("not private")
	}
	post(second, backupRequest{Action: "list"}, 200, &page)
	if len(page.Items) != 1 || page.Items[0] != saved {
		t.Fatal("list")
	}
	get := backupRequest{Action: "get", ID: saved.ID}
	var copy backupRequest
	post(stranger, get, 404, nil)
	post(second, get, 200, &copy)
	if !bytes.Equal(copy.Packet, in.Packet) || copy.Checksum != in.Checksum {
		t.Fatal("not restored")
	}
	var count int
	if err = db.QueryRow(ctx, `SELECT count(*) FROM rides_private.tracks`).Scan(&count); err != nil || count != 0 {
		t.Fatal("RLS scope")
	}
	del := backupRequest{Action: "delete", ID: saved.ID}
	post(one, del, 400, nil)
	del.Consent = true
	post(stranger, del, 404, nil)
	post(second, del, 200, nil)
	post(one, get, 404, nil)
	for i := range backupLimit - 1 {
		post(one, backupFixture(1760000000000+int64(i), 3), 200, nil)
	}
	owner, err := a.store.current(ctx, one)
	if err != nil {
		t.Fatal(err)
	}
	// Both clients attempt to use the final slot. Only one may commit.
	result := make(chan error, 2)
	for i := range 2 {
		go func() {
			_, err := a.store.backupAction(ctx, owner.ID, backupFixture(1760002000000+int64(i), 3))
			result <- err
		}()
	}
	x, y := <-result, <-result
	if !(x == nil && errors.Is(y, backupQuota) || y == nil && errors.Is(x, backupQuota)) {
		t.Fatal("concurrent quota", x, y)
	}
	post(one, backupFixture(1760000000000, 3), 200, nil)
	post(one, backupFixture(1760001000000, 3), 409, nil)
	// The other account can store the same bytes independently.
	post(stranger, backupFixture(1760000000000, 3), 200, nil)
	other, err := a.store.current(ctx, stranger)
	if err != nil {
		t.Fatal(err)
	}
	for i := range 16 {
		_, err := a.store.backupAction(ctx, other.ID, backupFixture(1760003000000+int64(i), 50000))
		if (i < 15 && err != nil) || (i == 15 && !errors.Is(err, backupQuota)) {
			t.Fatal("byte quota", i, err)
		}
	}
	if err = a.store.logout(ctx, one); err != nil {
		t.Fatal(err)
	}
	post(one, backupRequest{Action: "list"}, 401, nil)
}
