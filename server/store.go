package main

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type query struct {
	kind       string
	id, before int64
	limit      int
	parks      bool
}

type api struct {
	db    *pgxpool.Pool
	slots chan struct{}
	hot   frontPage
}

func newAPI(db *pgxpool.Pool) *api { return &api{db: db, slots: make(chan struct{}, 24)} }

func (a *api) ready(parent context.Context) bool {
	ctx, cancel := context.WithTimeout(parent, 1500*time.Millisecond)
	defer cancel()
	var ok bool
	err := a.db.QueryRow(ctx, `SELECT current_setting('transaction_read_only') = 'on'
      AND has_table_privilege(current_user,'ridge.public_trails','select')
      AND has_table_privilege(current_user,'ridge.public_posts','select')`).Scan(&ok)
	return err == nil && ok
}

type feed struct {
	Items []map[string]any `json:"items"`
	Next  *string          `json:"nextCursor"`
}

func (a *api) load(ctx context.Context, q query) ([]byte, error) {
	// Static column names and predicates. All client values are bound parameters.
	fields := `id,name,city,difficulty,distance_m AS "distanceM",ascent_m AS "ascentM",published_at AS "publishedAt",park,status,advisory,checked_at AS "checkedAt",valid_until AS "validUntil",samples,category`
	table := "ridge.public_trails"
	if q.kind == "posts" {
		table = "ridge.public_posts"
		fields = `id,author_name AS "author",title,trail_id::text AS "trailId",published_at AS "publishedAt"`
		if q.id != 0 {
			fields += ",body"
		} else {
			fields += `,left(body,220) AS "preview"`
		}
	} else if q.id != 0 {
		fields += ",description,points"
	}
	stmt := "SELECT " + fields + " FROM " + table
	where := " WHERE "
	if q.parks {
		stmt += " WHERE park IS NOT NULL"
		where = " AND "
	}
	var args []any
	switch {
	case q.id != 0:
		stmt += where + "id=$1"
		args = []any{q.id}
	case q.before > 0:
		stmt += where + "id < $1 ORDER BY id DESC LIMIT $2"
		args = []any{q.before, q.limit + 1}
	default:
		stmt += " ORDER BY id DESC LIMIT $1"
		args = []any{q.limit + 1}
	}
	rows, err := a.db.Query(ctx, stmt, args...)
	if err != nil {
		return nil, err
	}
	list, err := pgx.CollectRows(rows, pgx.RowToMap)
	if err != nil {
		return nil, err
	}
	if q.id > 0 && len(list) == 0 {
		return nil, pgx.ErrNoRows
	}
	if list == nil {
		list = []map[string]any{}
	}
	out := feed{Items: list}
	if q.id == 0 && len(list) > q.limit {
		out.Items = list[:q.limit]
		cursor := strconv.FormatInt(out.Items[q.limit-1]["id"].(int64), 10)
		out.Next = &cursor
	}
	for _, m := range out.Items {
		id, ok := m["id"].(int64)
		if !ok || id <= 0 {
			return nil, errors.New("invalid record ID")
		}
		m["id"] = strconv.FormatInt(id, 10)
		for _, field := range []string{"publishedAt", "checkedAt", "validUntil"} {
			if ts, ok := m[field].(time.Time); ok {
				m[field] = ts.UTC()
			}
		}
		if m["category"] == nil {
			delete(m, "category")
		}
		if q.kind == "trails" && m["park"] == nil {
			for _, key := range []string{"park", "status", "advisory", "checkedAt", "validUntil", "samples"} {
				delete(m, key)
			}
			if m["category"] == nil {
				delete(m, "points")
			}
		}
	}
	if q.id > 0 {
		return json.Marshal(list[0])
	}
	return json.Marshal(out)
}
