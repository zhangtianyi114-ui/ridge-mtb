package main

import (
	"context"
	"encoding/hex"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
)

const teamsPath = "/v1/community/teams"
const teamPageSize = 20

var (
	teamChanged = errors.New("membership changed")
	teamRetry   = errors.New("request already used")
)

type teamRequest struct {
	outingInput
	Action string `json:"action"`
	ID     int64  `json:"id"`
	Mine   bool   `json:"mine"`
	Query  string `json:"q"`
	Cursor int64  `json:"cursor"`
	Name   string `json:"name"`
	City   string `json:"city"`
	Intro  string `json:"intro"`
	Client string `json:"clientId"`
	Close  bool   `json:"close"`
}
type teamSummary struct {
	ID      int64  `json:"id"`
	Name    string `json:"name"`
	City    string `json:"city"`
	Intro   string `json:"intro"`
	Count   int    `json:"count"`
	Joined  bool   `json:"joined"`
	Captain bool   `json:"captain"`
}
type teamMember struct {
	Name    string `json:"name"`
	Mine    bool   `json:"mine"`
	Captain bool   `json:"captain"`
}
type teamPage struct {
	Items  []teamSummary `json:"items"`
	Cursor int64         `json:"cursor"`
}
type teamDetails struct {
	Team    teamSummary  `json:"team"`
	Members []teamMember `json:"members"`
	Cursor  int64        `json:"cursor"`
}

func teamText(x string, min, max int, multiline bool) bool {
	n := utf8.RuneCountInString(x)
	return n >= min && n <= max && !strings.ContainsFunc(x, func(r rune) bool {
		return r == utf8.RuneError || unicode.IsControl(r) && !(multiline && r == '\n') ||
			unicode.Is(unicode.Cf, r) || r == '\u2028' || r == '\u2029'
	})
}
func (m *teamRequest) valid() bool {
	m.Name = strings.TrimSpace(m.Name)
	m.City = strings.TrimSpace(m.City)
	m.Intro = strings.TrimSpace(m.Intro)
	m.Query = strings.TrimSpace(m.Query)
	if m.ID < 0 || m.Cursor < 0 || m.Close && m.Action != "leave" {
		return false
	}
	if m.isOuting() {
		return m.validOuting()
	}
	if m.outingInput != (outingInput{}) {
		return false
	}
	if m.Action == "create" {
		return m.ID == 0 && m.Cursor == 0 && !m.Mine && m.Query == "" && clientID.MatchString(m.Client) &&
			teamText(m.Name, 2, 30, false) && teamText(m.City, 1, 24, false) && teamText(m.Intro, 0, 180, true)
	}
	if m.Client != "" || m.Name != "" || m.City != "" || m.Intro != "" {
		return false
	}
	if m.Action == "list" {
		return m.ID == 0 && teamText(m.Query, 0, 48, false)
	}
	if m.ID == 0 || m.Query != "" || m.Mine {
		return false
	}
	return m.Action == "detail" || (m.Action == "join" || m.Action == "leave") && m.Cursor == 0
}
func (a *authAPI) teams(w http.ResponseWriter, r *http.Request) {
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
	var input teamRequest
	if !readJSON(w, r, &input) {
		return
	}
	if !input.valid() {
		problem(w, 400, "invalid_request")
		return
	}
	if input.Action == "create" && !a.canWrite(w, r, "teamCreation") {
		return
	}
	var result any
	switch input.Action {
	case "outings":
		result, err = a.store.outings(ctx, user.ID, input)
	case "plan", "attend", "withdraw", "cancel":
		var id int64
		id, err = a.store.changeOuting(ctx, user.ID, input)
		result = map[string]int64{"event": id}
	case "list":
		result, err = a.store.listTeams(ctx, user.ID, input)
	case "detail":
		result, err = a.store.teamDetail(ctx, user.ID, input)
	default:
		var id int64
		id, err = a.store.changeTeam(ctx, user.ID, input)
		result = map[string]int64{"id": id}
	}
	var pe *pgconn.PgError
	switch {
	case errors.Is(err, notTeamMember):
		problem(w, 403, "membership_required")
	case errors.Is(err, organizerOnly):
		problem(w, 403, "organizer_only")
	case errors.Is(err, outingClosed):
		problem(w, 409, "outing_closed")
	case errors.Is(err, badStart):
		problem(w, 400, "invalid_start")
	case errors.Is(err, pgx.ErrNoRows):
		problem(w, 404, "team_missing")
	case errors.Is(err, teamChanged):
		problem(w, 409, "membership_changed")
	case errors.Is(err, teamRetry):
		problem(w, 409, "retry_conflict")
	case errors.As(err, &pe) && pe.Code == "23505" && pe.ConstraintName == "team_live_name":
		problem(w, 409, "name_taken")
	case err != nil:
		fail(w, err)
	default:
		reply(w, 200, result)
	}
}

const teamColumns = `SELECT d.id,d.name,d.city,d.intro,
 (SELECT count(*) FROM teams.members m WHERE m.team=d.id),
 EXISTS(SELECT FROM teams.members m WHERE m.team=d.id AND m.rider=$1),
 coalesce((SELECT m.rider=$1 FROM teams.members m WHERE m.team=d.id ORDER BY m.seat LIMIT 1),false)
 FROM teams.directory d WHERE d.closed_at IS NULL`

func scanTeam(row pgx.Row) (teamSummary, error) {
	var x teamSummary
	err := row.Scan(&x.ID, &x.Name, &x.City, &x.Intro, &x.Count, &x.Joined, &x.Captain)
	return x, err
}

func (s store) listTeams(ctx context.Context, uid string, in teamRequest) (teamPage, error) {
	page := teamPage{Items: make([]teamSummary, 0, teamPageSize)}
	// strpos treats % and _ as literal characters, including in user-chosen names.
	rows, err := s.db.Query(ctx, teamColumns+`
  AND ($2::bigint=0 OR d.id<$2)
  AND (NOT $3::boolean OR EXISTS(SELECT FROM teams.members m WHERE m.team=d.id AND m.rider=$1))
  AND (strpos(lower(d.name),lower($4))>0 OR strpos(lower(d.city),lower($4))>0)
  ORDER BY d.id DESC LIMIT $5`, uid, in.Cursor, in.Mine, in.Query, teamPageSize+1)
	if err != nil {
		return page, err
	}
	defer rows.Close()
	for rows.Next() {
		if len(page.Items) == teamPageSize {
			page.Cursor = page.Items[teamPageSize-1].ID
			break
		}
		item, err := scanTeam(rows)
		if err != nil {
			return page, err
		}
		page.Items = append(page.Items, item)
	}
	return page, rows.Err()
}

func (s store) teamDetail(ctx context.Context, uid string, in teamRequest) (teamDetails, error) {
	out := teamDetails{Members: []teamMember{}}
	// Membership, captain and roster must describe the same database snapshot.
	tx, err := s.db.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly})
	if err != nil {
		return out, err
	}
	defer tx.Rollback(ctx)
	out.Team, err = scanTeam(tx.QueryRow(ctx, teamColumns+" AND d.id=$2", uid, in.ID))
	if err != nil || !out.Team.Joined {
		return out, err
	}
	rows, err := tx.Query(ctx, `SELECT seat,rider::text FROM teams.members
  WHERE team=$1 AND seat>$2 ORDER BY seat LIMIT $3`, in.ID, in.Cursor, teamPageSize+1)
	if err != nil {
		return out, err
	}
	defer rows.Close()
	var seat int64
	for rows.Next() {
		if len(out.Members) == teamPageSize {
			out.Cursor = seat
			break
		}
		var rider string
		if err = rows.Scan(&seat, &rider); err != nil {
			return out, err
		}
		// Different aliases per team. No contact data, profile or account UUID in responses.
		out.Members = append(out.Members, teamMember{
			Name: s.teamAlias(in.ID, rider),
			Mine: uid == rider, Captain: in.Cursor == 0 && len(out.Members) == 0,
		})
	}
	return out, rows.Err()
}

func (s store) changeTeam(ctx context.Context, uid string, in teamRequest) (int64, error) {
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback(ctx)
	id := in.ID
	if in.Action == "create" {
		// Serialize retries on different devices without serializing unrelated riders.
		if _, err = tx.Exec(ctx, "SELECT pg_advisory_xact_lock(hashtextextended($1,5))", uid); err != nil {
			return 0, err
		}
		var match, closed bool
		err = tx.QueryRow(ctx, `SELECT id, name=$3 AND city=$4 AND intro=$5,closed_at IS NOT NULL
    FROM teams.directory WHERE creator=$1 AND request_id=$2`, uid, in.Client, in.Name, in.City, in.Intro).Scan(&id, &match, &closed)
		if err == nil {
			if !match || closed {
				return 0, teamRetry
			}
			return id, nil
		}
		if !errors.Is(err, pgx.ErrNoRows) {
			return 0, err
		}
		var count int
		if err = tx.QueryRow(ctx, "SELECT count(*) FROM teams.directory WHERE creator=$1 AND created_at>now()-interval '1 minute'", uid).Scan(&count); err != nil {
			return 0, err
		}
		if count >= 3 {
			return 0, throttled
		}
		err = tx.QueryRow(ctx, `INSERT INTO teams.directory(creator,request_id,name,city,intro)
    VALUES($1,$2,$3,$4,$5) RETURNING id`, uid, in.Client, in.Name, in.City, in.Intro).Scan(&id)
		if err != nil {
			return 0, err
		}
	} else {
		// Lock the team before checking the roster so simultaneous joins and exits
		// cannot leave an empty team or silently disband a newly joined one.
		var closed bool
		err = tx.QueryRow(ctx, "SELECT closed_at IS NOT NULL FROM teams.directory WHERE id=$1 FOR UPDATE", id).Scan(&closed)
		if err != nil {
			return 0, err
		}
		if closed {
			if in.Action == "leave" {
				return id, nil
			}
			return 0, pgx.ErrNoRows
		}
	}
	if in.Action == "leave" {
		cmd, err := tx.Exec(ctx, "DELETE FROM teams.members WHERE team=$1 AND rider=$2", id, uid)
		if err != nil {
			return 0, err
		}
		if cmd.RowsAffected() == 0 {
			return id, nil
		}
		var last bool
		if err = tx.QueryRow(ctx, "SELECT NOT EXISTS(SELECT FROM teams.members WHERE team=$1)", id).Scan(&last); err != nil {
			return 0, err
		}
		if last != in.Close {
			return 0, teamChanged
		}
		// Membership deletion removes signups through the composite FK. Do not
		// leave future rides active without their organizer.
		if _, err = tx.Exec(ctx, "UPDATE teams.outings SET canceled_at=now() WHERE team=$1 AND host=$2 AND starts_at>now() AND canceled_at IS NULL", id, uid); err != nil {
			return 0, err
		}
		if last {
			if _, err = tx.Exec(ctx, "UPDATE teams.directory SET closed_at=now() WHERE id=$1", id); err != nil {
				return 0, err
			}
		}
	} else {
		if _, err = tx.Exec(ctx, "INSERT INTO teams.members(team,rider) VALUES($1,$2) ON CONFLICT DO NOTHING", id, uid); err != nil {
			return 0, err
		}
	}
	return id, tx.Commit(ctx)
}

func (s store) teamAlias(id int64, rider string) string {
	alias := s.key("teams/alias/v1/" + strconv.FormatInt(id, 10) + "/" + rider)
	return "骑友 " + strings.ToUpper(hex.EncodeToString(alias[:5]))
}
