package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync"
	"testing"
)

func request(a *api, method, path, etag string) *httptest.ResponseRecorder {
	w := httptest.NewRecorder()
	r := httptest.NewRequest(method, path, nil)
	if etag != "" {
		r.Header.Set("If-None-Match", etag)
	}
	a.ServeHTTP(w, r)
	return w
}

func TestInput(t *testing.T) {
	for _, c := range []struct {
		path   string
		status int
	}{
		{"/v1/trails?limit=0", 400}, {"/v1/trails?limit=31", 400}, {"/v1/trails?limit=1&limit=2", 400},
		{"/v1/trails?cursor=9223372036854775808", 400}, {"/v1/trails?cursor=abc", 400},
		{"/v1/community/posts?author=3", 400}, {"/v1/trails/-2", 404}, {"/v1/trails/2?limit=2", 400},
		{"/v1/trails/1/extra", 404}, {"/v1/community/posts/01", 404}, {"/v1/community/posts/", 404},
		{"/v1/me/activities", 404}, {"/health", 200},
	} {
		w := request(newAPI(nil), "GET", c.path, "")
		if w.Code != c.status {
			t.Errorf("%q got %d", c.path, w.Code)
		}
	}
	for _, m := range []string{"POST", "PUT", "DELETE", "PATCH"} {
		if request(newAPI(nil), m, "/v1/trails", "").Code != 405 {
			t.Errorf("%s accepted", m)
		}
	}
}
func TestAvailability(t *testing.T) {
	a := newAPI(nil)
	for i := 0; i < cap(a.slots); i++ {
		a.slots <- struct{}{}
	}
	if w := request(a, "GET", "/v1/trails", ""); w.Code != 503 || w.Header().Get("Retry-After") != "2" {
		t.Fatal("not bounded")
	}
	if request(a, "GET", "/health", "").Code != 200 {
		t.Fatal("liveness must remain available")
	}
}
func TestIsolatedDatabase(t *testing.T) {
	dsn := os.Getenv("RIDGE_TEST_DSN")
	if dsn == "" {
		t.Skip("requires isolated ridge_local test cluster with fixture.sql")
	}
	ctx := context.Background()
	db, err := database(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	var name, user string
	var baseRead, baseWrite bool
	err = db.QueryRow(ctx, "SELECT current_database(),current_user,has_table_privilege(current_user,'ridge.posts','select'),has_table_privilege(current_user,'ridge.trails','insert')").Scan(&name, &user, &baseRead, &baseWrite)
	if err != nil || name != "ridge_local" || user != "ridge_api" || baseRead || baseWrite {
		t.Fatalf("role or db mismatch %s %s %t %t %v", name, user, baseRead, baseWrite, err)
	}
	a := newAPI(db)
	if w := request(a, "GET", "/readyz", ""); w.Code != 200 {
		t.Fatal(w.Code)
	}
	for _, path := range []string{"/v1/trails/5001", "/v1/trails/5002", "/v1/trails/5003", "/v1/community/posts/20002", "/v1/community/posts/20003", "/v1/community/posts/20004"} {
		if w := request(a, "GET", path, ""); w.Code != 404 || strings.Contains(w.Body.String(), "hidden") {
			t.Fatal(path, w.Code)
		}
	}
	for _, path := range []string{"/v1/trails", "/v1/community/posts"} {
		w := request(a, "GET", path, "")
		if w.Code != 200 || !json.Valid(w.Body.Bytes()) {
			t.Fatal(path, w.Code)
		}
		tag := w.Header().Get("ETag")
		if tag == "" || request(a, "GET", path, tag).Code != 304 {
			t.Fatal("conditional read failed")
		}
		if h := request(a, "HEAD", path, ""); h.Body.Len() != 0 || h.Code != 200 {
			t.Fatal("HEAD")
		}
		var page feed
		if err = json.Unmarshal(w.Body.Bytes(), &page); err != nil || len(page.Items) != 20 || page.Next == nil {
			t.Fatal("invalid page", err)
		}
		if path == "/v1/community/posts" && page.Items[0]["trailId"] != nil {
			t.Fatal("hidden trail disclosed")
		}
		id := page.Items[0]["id"].(string)
		detail := request(a, "GET", path+"/"+id, "")
		if detail.Code != 200 || !json.Valid(detail.Body.Bytes()) {
			t.Fatal("detail", detail.Code)
		}
		seen := map[any]bool{}
		for _, m := range page.Items {
			seen[m["id"]] = true
		}
		next := request(a, "GET", path+"?limit=30&cursor="+*page.Next, "")
		if err = json.Unmarshal(next.Body.Bytes(), &page); err != nil || len(page.Items) != 30 {
			t.Fatal("page 2", err)
		}
		for _, m := range page.Items {
			if seen[m["id"]] {
				t.Fatal("duplicate records")
			}
		}
		last := request(a, "GET", path+"?cursor=1", "")
		if last.Body.String() != `{"items":[],"nextCursor":null}` {
			t.Fatalf("last page: %s", last.Body.String())
		}
	}
	server := httptest.NewServer(a)
	defer server.Close()
	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 15; j++ {
				resp, e := server.Client().Get(server.URL + "/v1/community/posts")
				if e != nil {
					t.Error(e)
					return
				}
				_, _ = io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
				if resp.StatusCode != http.StatusOK {
					t.Error(resp.StatusCode)
					return
				}
			}
		}()
	}
	wg.Wait()
}
