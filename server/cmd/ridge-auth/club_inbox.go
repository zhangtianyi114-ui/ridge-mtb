package main

import (
	"context"
	"time"
)

// Each row is a current summary for a post or comment owned by the viewer.
// Hearts have no timestamps. Never infer a like time or reveal who liked it.
type clubNotice struct {
	ID      int64      `json:"id"`
	Thread  int64      `json:"thread"`
	Text    string     `json:"text"`
	Likes   int        `json:"likes"`
	Replies int        `json:"replies"`
	Latest  *clubReply `json:"latest,omitempty"`
}
type clubReply struct {
	Name string    `json:"name"`
	Text string    `json:"text"`
	At   time.Time `json:"at"`
}
type clubInboxPage struct {
	Items  []clubNotice `json:"items"`
	Before int64        `json:"before"`
}

func (s store) clubInbox(ctx context.Context, uid string, before int64) (clubInboxPage, error) {
	page := clubInboxPage{Items: make([]clubNotice, 0, 15)}
	// The sort key is the newest visible reply by someone else, falling
	// back to the original message ID. These sets are disjoint; replies
	// have a single parent, so the scalar cursor is unique. All summaries
	// are scoped to the authenticated user, never a caller-provided rider.
	rows, err := s.db.Query(ctx, `
        SELECT m.id, coalesce(m.parent,m.id), m.body, h.likes,
               coalesce(c.total,0), coalesce(c.owner::text,''), coalesce(c.body,''),
               coalesce(c.created_at,m.created_at), coalesce(c.id,m.id) AS cursor_id,
               coalesce((SELECT nickname FROM club.profiles WHERE owner=c.owner),'')
        FROM club.messages m
        CROSS JOIN LATERAL (
            SELECT count(*) AS likes FROM club.hearts h
            WHERE h.message=m.id AND h.rider<>$1 AND club.connected(h.rider,$1)
        ) h
        LEFT JOIN LATERAL (
            SELECT r.id,r.owner,r.body,r.created_at,count(*) OVER () AS total
            FROM club.messages r
            WHERE r.parent=m.id AND r.owner<>$1 AND club.connected(r.owner,$1)
              AND NOT EXISTS (SELECT FROM club.reports WHERE message=r.id AND rider=$1)
            ORDER BY r.id DESC LIMIT 1
        ) c ON true
        WHERE m.owner=$1 AND (h.likes>0 OR c.id IS NOT NULL)
          AND NOT EXISTS(SELECT FROM club.messages root WHERE root.id=m.parent AND NOT club.connected(root.owner,$1))
          AND NOT EXISTS (SELECT FROM club.reports WHERE rider=$1 AND message IN (m.id,m.parent))
          AND ($2::bigint=0 OR coalesce(c.id,m.id)<$2)
        ORDER BY cursor_id DESC LIMIT 16`, uid, before)
	if err != nil {
		return page, err
	}
	defer rows.Close()
	var cursor int64
	for rows.Next() {
		if len(page.Items) == 15 {
			page.Before = cursor
			break
		}
		var n clubNotice
		var latest clubReply
		var owner string
		if err = rows.Scan(&n.ID, &n.Thread, &n.Text, &n.Likes, &n.Replies, &owner, &latest.Text, &latest.At, &cursor, &latest.Name); err != nil {
			return page, err
		}
		if n.Replies > 0 {
			if latest.Name == "" {
				latest.Name = s.clubName(owner)
			}
			n.Latest = &latest
		}
		page.Items = append(page.Items, n)
	}
	return page, rows.Err()
}
