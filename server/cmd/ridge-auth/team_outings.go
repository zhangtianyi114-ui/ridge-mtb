package main

import (
	"context"
	"errors"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

var (
	notTeamMember = errors.New("team membership required")
	organizerOnly = errors.New("only the organizer may cancel")
	outingClosed  = errors.New("outing unavailable")
	badStart      = errors.New("invalid outing date")
)

type outingInput struct {
	Event   int64  `json:"event"`
	Start   int64  `json:"start"`
	Title   string `json:"title"`
	Meeting string `json:"meeting"`
	Notes   string `json:"notes"`
}
type outingSummary struct {
	Event      int64  `json:"event"`
	Start      int64  `json:"start"`
	Title      string `json:"title"`
	Meeting    string `json:"meeting"`
	Notes      string `json:"notes"`
	Host       string `json:"host"`
	Organizing bool   `json:"organizing"`
	Attending  bool   `json:"attending"`
	Canceled   bool   `json:"canceled"`
	Count      int    `json:"count"`
}
type outingPage struct {
	Items  []outingSummary `json:"items"`
	Cursor int64           `json:"cursor"`
}

func (in teamRequest) isOuting() bool {
	switch in.Action {
	case "outings", "plan", "attend", "withdraw", "cancel":
		return true
	}
	return false
}
func (in *teamRequest) validOuting() bool {
	if in.ID <= 0 || in.Mine || in.Name != "" || in.Query != "" || in.City != "" || in.Intro != "" || in.Close {
		return false
	}
	if in.Action == "plan" {
		in.Title = strings.TrimSpace(in.Title)
		in.Meeting = strings.TrimSpace(in.Meeting)
		in.Notes = strings.TrimSpace(in.Notes)
		return in.Cursor == 0 && in.Event == 0 && clientID.MatchString(in.Client) &&
			in.Start > 0 && in.Start <= 253402300799 && teamText(in.Title, 2, 40, false) &&
			teamText(in.Meeting, 1, 100, false) && teamText(in.Notes, 0, 300, true)
	}
	if in.Client != "" || in.Title != "" || in.Meeting != "" || in.Notes != "" || in.Start != 0 {
		return false
	}
	if in.Action == "outings" {
		return in.Event == 0
	}
	return in.Event > 0 && in.Cursor == 0
}
func requireMember(ctx context.Context, tx pgx.Tx, id int64, uid string) error {
	var ok bool
	err := tx.QueryRow(ctx, `SELECT EXISTS(SELECT FROM teams.members m JOIN teams.directory d ON d.id=m.team
  WHERE m.team=$1 AND m.rider=$2 AND d.closed_at IS NULL)`, id, uid).Scan(&ok)
	if err != nil {
		return err
	}
	if !ok {
		return notTeamMember
	}
	return nil
}
func (s store) outings(ctx context.Context, uid string, in teamRequest) (outingPage, error) {
	page := outingPage{Items: []outingSummary{}}
	tx, err := s.db.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly})
	if err != nil {
		return page, err
	}
	defer tx.Rollback(ctx)
	if err = requireMember(ctx, tx, in.ID, uid); err != nil {
		return page, err
	}
	rows, err := tx.Query(ctx, `SELECT o.id,extract(epoch from o.starts_at)::bigint,o.title,o.meeting,o.notes,o.host::text,
 o.canceled_at IS NOT NULL,
 EXISTS(SELECT FROM teams.signups x WHERE x.team=o.team AND x.outing=o.id AND x.rider=$2),
 (SELECT count(*) FROM teams.signups x WHERE x.team=o.team AND x.outing=o.id)
 FROM teams.outings o WHERE o.team=$1 AND o.starts_at>now() AND
 ($3::bigint=0 OR (o.starts_at,o.id)>(SELECT starts_at,id FROM teams.outings WHERE team=$1 AND id=$3))
 ORDER BY o.starts_at,o.id LIMIT $4`, in.ID, uid, in.Cursor, teamPageSize+1)
	if err != nil {
		return page, err
	}
	defer rows.Close()
	for rows.Next() {
		if len(page.Items) == teamPageSize {
			page.Cursor = page.Items[teamPageSize-1].Event
			break
		}
		var o outingSummary
		var host string
		err = rows.Scan(&o.Event, &o.Start, &o.Title, &o.Meeting, &o.Notes, &host, &o.Canceled, &o.Attending, &o.Count)
		if err != nil {
			return page, err
		}
		o.Host = s.teamAlias(in.ID, host)
		o.Organizing = host == uid
		if o.Canceled {
			o.Count = 0
			o.Attending = false
			o.Meeting = ""
			o.Notes = ""
		}
		page.Items = append(page.Items, o)
	}
	return page, rows.Err()
}
func (s store) changeOuting(ctx context.Context, uid string, in teamRequest) (int64, error) {
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback(ctx)
	// Same lock as join/leave: a concurrent exit cannot race a signup or publication.
	var id int64
	err = tx.QueryRow(ctx, "SELECT id FROM teams.directory WHERE id=$1 AND closed_at IS NULL FOR UPDATE", in.ID).Scan(&id)
	if errors.Is(err, pgx.ErrNoRows) {
		return 0, notTeamMember
	}
	if err != nil {
		return 0, err
	}
	if err = requireMember(ctx, tx, id, uid); err != nil {
		return 0, err
	}
	event := in.Event
	if in.Action == "plan" {
		start := time.Unix(in.Start, 0).UTC()
		var same bool
		err = tx.QueryRow(ctx, `SELECT id,title=$4 AND meeting=$5 AND notes=$6 AND starts_at=$7 AND canceled_at IS NULL
   FROM teams.outings WHERE team=$1 AND host=$2 AND request_id=$3`,
			id, uid, in.Client, in.Title, in.Meeting, in.Notes, start).Scan(&event, &same)
		if err == nil {
			if !same {
				return 0, teamRetry
			}
			return event, nil
		}
		if !errors.Is(err, pgx.ErrNoRows) {
			return 0, err
		}
		if !start.After(time.Now()) {
			return 0, badStart
		}
		var size int
		if err = tx.QueryRow(ctx, "SELECT count(*) FROM teams.outings WHERE team=$1 AND host=$2 AND created_at>now()-interval '1 minute'", id, uid).Scan(&size); err != nil {
			return 0, err
		}
		if size >= 5 {
			return 0, throttled
		}
		err = tx.QueryRow(ctx, `INSERT INTO teams.outings(team,host,request_id,title,meeting,notes,starts_at)
   VALUES($1,$2,$3,$4,$5,$6,$7) RETURNING id`, id, uid, in.Client, in.Title, in.Meeting, in.Notes, start).Scan(&event)
		if err != nil {
			return 0, err
		}
	} else {
		var mine, canceled, started bool
		err = tx.QueryRow(ctx, "SELECT host=$3,canceled_at IS NOT NULL,starts_at<=clock_timestamp() FROM teams.outings WHERE team=$1 AND id=$2", id, event, uid).Scan(&mine, &canceled, &started)
		if errors.Is(err, pgx.ErrNoRows) {
			return 0, outingClosed
		}
		if err != nil {
			return 0, err
		}
		if in.Action == "cancel" && !mine {
			return 0, organizerOnly
		}
		if in.Action == "cancel" && canceled {
			return event, nil
		}
		if started || canceled || mine && in.Action == "withdraw" {
			return 0, outingClosed
		}
	}
	switch in.Action {
	case "cancel":
		_, err = tx.Exec(ctx, "UPDATE teams.outings SET canceled_at=now() WHERE team=$1 AND id=$2", id, event)
	case "withdraw":
		_, err = tx.Exec(ctx, "DELETE FROM teams.signups WHERE team=$1 AND outing=$2 AND rider=$3", id, event, uid)
	default:
		_, err = tx.Exec(ctx, "INSERT INTO teams.signups(team,outing,rider) VALUES($1,$2,$3) ON CONFLICT DO NOTHING", id, event, uid)
	}
	if err != nil {
		return 0, err
	}
	return event, tx.Commit(ctx)
}
