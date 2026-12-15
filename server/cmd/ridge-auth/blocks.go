package main

import (
	"net/http"
	"strings"
)

const blocksPath = "/v1/community/blocks"

type blockInput struct {
	Action  string `json:"action"`
	Message int64  `json:"message"`
	ID      int64  `json:"id"`
	Before  int64  `json:"before"`
}

type blockItem struct {
	ID   int64  `json:"id"`
	Name string `json:"name"`
}

func (a *authAPI) blocks(w http.ResponseWriter, r *http.Request) {
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !ok || len(r.Header.Values("Authorization")) != 1 || !validOpaque(token) {
		fail(w, denied)
		return
	}
	ctx := r.Context()
	user, err := a.store.current(ctx, token)
	if err != nil {
		fail(w, err)
		return
	}
	var in blockInput
	if !readJSON(w, r, &in) {
		return
	}
	switch {
	case in.Action == "block" && in.Message > 0 && in.ID == 0 && in.Before == 0:
		cmd, err := a.store.db.Exec(ctx, `INSERT INTO club.blocks(viewer,hidden,nickname)
            SELECT $1,m.owner,coalesce((SELECT nickname FROM club.profiles WHERE owner=m.owner),'') FROM club.messages m WHERE m.id=$2 AND m.owner<>$1 AND club.connected(m.owner,$1)
            AND NOT EXISTS(SELECT FROM club.messages root WHERE root.id=m.parent AND NOT club.connected(root.owner,$1))
            ON CONFLICT DO NOTHING`, user.ID, in.Message)
		if err != nil {
			fail(w, err)
			return
		}
		if cmd.RowsAffected() == 0 {
			var already bool
			if err = a.store.db.QueryRow(ctx, `SELECT EXISTS(SELECT FROM club.blocks b JOIN club.messages m ON m.owner=b.hidden
              WHERE b.viewer=$1 AND m.id=$2)`, user.ID, in.Message).Scan(&already); err != nil {
				fail(w, err)
				return
			}
			if !already {
				problem(w, 404, "missing")
				return
			}
		}
		reply(w, 200, map[string]bool{"ok": true})
	case in.Action == "unblock" && in.ID > 0 && in.Message == 0 && in.Before == 0:
		if _, err = a.store.db.Exec(ctx, `DELETE FROM club.blocks WHERE id=$1 AND viewer=$2`, in.ID, user.ID); err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, map[string]bool{"ok": true})
	case in.Action == "list" && in.Message == 0 && in.ID == 0 && in.Before >= 0:
		// Only the viewer can manage their own relationships. Use a stable
		// alias, not the hidden rider's current photo or other profile data.
		rows, err := a.store.db.Query(ctx, `SELECT b.id,b.hidden::text,b.nickname FROM club.blocks b WHERE b.viewer=$1
               AND ($2::bigint=0 OR b.id<$2) ORDER BY b.id DESC LIMIT 31`, user.ID, in.Before)
		if err != nil {
			fail(w, err)
			return
		}
		defer rows.Close()
		list := make([]blockItem, 0, 30)
		var next int64
		for rows.Next() {
			if len(list) == 30 {
				next = list[len(list)-1].ID
				break
			}
			var item blockItem
			var hidden string
			if err = rows.Scan(&item.ID, &hidden, &item.Name); err != nil {
				fail(w, err)
				return
			}
			if item.Name == "" {
				item.Name = a.store.clubName(hidden)
			}
			list = append(list, item)
		}
		if err = rows.Err(); err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, map[string]any{"items": list, "before": next})
	default:
		problem(w, 400, "invalid_request")
	}
}
