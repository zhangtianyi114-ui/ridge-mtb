package main

import (
	"encoding/json"
	"errors"
	"github.com/jackc/pgx/v5"
	"net/http"
	"strconv"
	"strings"
	"unicode/utf8"
)

const reviewsPath = "/admin/route-submissions"

func (a *server) reviewRoutes(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	if r.Method == "GET" {
		offset, _ := strconv.Atoi(r.URL.Query().Get("offset"))
		var data json.RawMessage
		err := a.db.QueryRow(ctx, `SELECT json_build_object('items',coalesce(json_agg(v),'[]')) FROM
      (SELECT id::text,name,city,category,difficulty,meters,points,stage,reason FROM route_review.items
       ORDER BY (stage='pending') DESC,updated_at DESC,id::bigint DESC LIMIT 10 OFFSET $1) v`, offset).Scan(&data)
		if err != nil {
			fail(w, 503, "unavailable")
			return
		}
		respond(w, 200, data)
		return
	}
	var in struct {
		ID, Action, Reason string
		Confirmed          bool
	}
	if !read(w, r, &in) {
		return
	}
	id, ok := parseID(in.ID)
	if !ok || !in.Confirmed {
		fail(w, 400, "confirm")
		return
	}
	old, next := "pending", "published"
	switch in.Action {
	case "return":
		next = "returned"
		in.Reason = strings.TrimSpace(in.Reason)
		if in.Reason == "" || utf8.RuneCountInString(in.Reason) > 200 {
			fail(w, 422, "reason")
			return
		}
	case "withdraw":
		old = "published"
		next = "withdrawn"
		in.Reason = ""
	case "publish":
		in.Reason = ""
	default:
		fail(w, 400, "action")
		return
	}
	var updated string
	err := a.db.QueryRow(ctx, `UPDATE route_review.items SET stage=$1,reason=$2 WHERE id=$3 AND stage=$4 RETURNING id::text`, next, in.Reason, id, old).Scan(&updated)
	if errors.Is(err, pgx.ErrNoRows) {
		fail(w, 409, "changed")
		return
	}
	if err != nil {
		fail(w, 503, "unavailable")
		return
	}
	respond(w, 200, map[string]string{"id": updated, "stage": next})
}
