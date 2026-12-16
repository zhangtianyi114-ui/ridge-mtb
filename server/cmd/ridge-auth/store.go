package main

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"regexp"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"
)

var (
	denied = errors.New("verification rejected")
	full   = errors.New("preview closed")
	mobile = regexp.MustCompile(`^1[3-9][0-9]{9}$`)
)

type account struct {
	ID        string    `json:"id"`
	LastFour  string    `json:"lastFour"`
	ExpiresAt time.Time `json:"expiresAt"`
}
type session struct {
	Account account `json:"account"`
	Token   string  `json:"sessionToken"`
}

func opaque() string {
	var data [32]byte
	rand.Read(data[:])
	return base64.RawURLEncoding.EncodeToString(data[:])
}
func validOpaque(s string) bool {
	if len(s) != 43 || strings.ContainsAny(s, "\r\n") {
		return false
	}
	data, err := base64.RawURLEncoding.Strict().DecodeString(s)
	return err == nil && len(data) == 32
}
func digest(s string) []byte {
	hash := sha256.Sum256([]byte(s))
	return hash[:]
}
func normalize(number string) (string, error) {
	if len(number) == 14 && strings.HasPrefix(number, "+86") {
		number = number[3:]
	} else if len(number) == 13 && strings.HasPrefix(number, "86") {
		number = number[2:]
	}
	if !mobile.MatchString(number) {
		return "", denied
	}
	return number, nil
}

type store struct {
	db          *pgxpool.Pool
	phoneSecret []byte
}

func (s store) ready(ctx context.Context) bool {
	var ok bool
	err := s.db.QueryRow(ctx, `SELECT current_user='ridge_auth'
 AND has_table_privilege(current_user, 'auth.accounts', 'SELECT')
 AND has_table_privilege(current_user, 'auth.sessions', 'DELETE')
 AND has_column_privilege(current_user, 'auth.flows', 'proof_digest', 'UPDATE')
 AND has_column_privilege(current_user, 'auth.preview', 'issued', 'UPDATE')
 AND has_column_privilege(current_user, 'auth.sms_budget', 'issued', 'UPDATE')
 AND has_column_privilege(current_user, 'auth.sms_flows', 'attempts', 'UPDATE')
 AND NOT has_schema_privilege(current_user, 'ridge', 'USAGE')
 FROM auth.preview WHERE singleton`).Scan(&ok)
	return err == nil && ok
}

// Reserve before contacting the provider. The database serializes concurrent
// reservations across processes. Never refund an uncertain network outcome.
func (s store) reserve(ctx context.Context, flow string) error {
	return s.reserveBound(ctx, flow, nil)
}
func (s store) reserveBound(ctx context.Context, flow string, binding []byte) error {
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	r, err := tx.Exec(ctx, `UPDATE auth.preview SET issued=issued+1
 WHERE singleton AND issued<cap AND now()+interval '900 seconds' < ends_at`)
	if err != nil {
		return err
	}
	if r.RowsAffected() != 1 {
		return full
	}
	if _, err = tx.Exec(ctx, `INSERT INTO auth.flows(digest,closure_binding) VALUES ($1,$2)`, digest(flow), binding); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// Each flow and each provider proof can be used at most once, even in races.
// Alibaba's Verify API returns no flow identifier. The local flow is an
// additional one-time gate, not evidence of phone ownership.
func (s store) consume(ctx context.Context, flow, proof string) error {
	return s.consumeBound(ctx, flow, proof, nil)
}
func (s store) consumeBound(ctx context.Context, flow, proof string, binding []byte) error {
	r, err := s.db.Exec(ctx, `UPDATE auth.flows SET proof_digest=$2 WHERE digest=$1
 AND proof_digest IS NULL AND now()<expires_at AND closure_binding IS NOT DISTINCT FROM $3`, digest(flow), digest(proof), binding)
	var pgErr *pgconn.PgError
	if errors.As(err, &pgErr) && pgErr.Code == "23505" {
		return denied
	}
	if err != nil {
		return err
	}
	if r.RowsAffected() != 1 {
		return denied
	}
	return nil
}

func (s store) login(ctx context.Context, phone string) (session, error) {
	number, err := normalize(phone)
	if err != nil {
		return session{}, err
	}
	return s.issueSession(ctx, s.key("phone/v1/+86"+number), number[7:])
}

func (s store) issueSession(ctx context.Context, phoneKey []byte, suffix string) (session, error) {
	out := session{Token: opaque()}
	// Do not store the full phone number, plaintext session or provider tokens.
	err := s.db.QueryRow(ctx, `WITH rider AS (
 INSERT INTO auth.accounts(phone_key,last_four) VALUES ($1,$2)
 ON CONFLICT (phone_key) DO UPDATE SET last_login=now() RETURNING id,last_four
 ), logged_in AS (
 INSERT INTO auth.sessions(digest,account_id) SELECT $3,id FROM rider RETURNING account_id,expires_at
 ) SELECT rider.id::text,rider.last_four,logged_in.expires_at FROM rider
 JOIN logged_in ON logged_in.account_id=rider.id`, phoneKey, suffix, digest(out.Token)).
		Scan(&out.Account.ID, &out.Account.LastFour, &out.Account.ExpiresAt)
	if err != nil {
		return session{}, err
	}
	recordIdentity(ctx, out.Account.ID)
	return out, nil
}

func (s store) current(ctx context.Context, token string) (account, error) {
	var a account
	err := s.db.QueryRow(ctx, `SELECT a.id::text,a.last_four,s.expires_at FROM auth.sessions s
 JOIN auth.accounts a ON s.account_id=a.id WHERE s.digest=$1 AND now()<s.expires_at`, digest(token)).
		Scan(&a.ID, &a.LastFour, &a.ExpiresAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return account{}, denied
	}
	if err == nil {
		recordIdentity(ctx, a.ID)
	}
	return a, err
}
func (s store) logout(ctx context.Context, token string) error {
	_, err := s.db.Exec(ctx, `DELETE FROM auth.sessions WHERE digest=$1 OR expires_at<=now()`, digest(token))
	return err
}

func (s store) key(input string) []byte {
	mac := hmac.New(sha256.New, s.phoneSecret)
	mac.Write([]byte("RIDGE/" + input))
	return mac.Sum(nil)
}
