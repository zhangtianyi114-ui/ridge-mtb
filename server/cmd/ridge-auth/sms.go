package main

import (
	"context"
	"errors"
	"github.com/jackc/pgx/v5"
	"net/http"
	"net/netip"
	"regexp"
)

const (
	sendPath    = "/v1/auth/sms/send"
	checkPath   = "/v1/auth/sms/verify"
	optionsPath = "/v1/auth/options"
)

var (
	throttled = errors.New("cooldown")
	daily     = errors.New("daily limit")
	validCode = regexp.MustCompile("^[0-9]{6}$")
)

type smsProvider interface {
	send(context.Context, string, string) error
	check(context.Context, string, string, string) error
}
type methods struct {
	Fusion bool `json:"fusion"`
	SMS    bool `json:"sms"`
}

func (s store) available(ctx context.Context) (methods, error) {
	var m methods
	err := s.db.QueryRow(ctx, `SELECT f.issued < f.cap AND now()+interval '900 seconds'<f.ends_at, s.issued < s.cap
  FROM auth.preview f CROSS JOIN auth.sms_budget s WHERE f.singleton AND s.singleton`).Scan(&m.Fusion, &m.SMS)
	return m, err
}

func (s store) reserveSMS(ctx context.Context, phone, ip, flow string) error {
	return s.reserveBoundSMS(ctx, phone, ip, flow, nil)
}
func (s store) reserveBoundSMS(ctx context.Context, phone, ip, flow string, binding []byte) error {
	addr, err := netip.ParseAddr(ip)
	if err != nil {
		return denied
	}
	addr = addr.Unmap()
	if addr.Is6() {
		addr = netip.PrefixFrom(addr, 64).Masked().Addr()
	}
	ph, peer := s.key("phone/v1/+86"+phone), s.key("peer/v1/"+addr.String())
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	// Lock the one shared row before checking the rolling windows. Check limits
	// again in PostgreSQL so that restarts and other workers cannot bypass them.
	tag, err := tx.Exec(ctx, "UPDATE auth.sms_budget SET issued=issued+1 WHERE singleton AND issued<cap AND issued<50")
	if err != nil {
		return err
	}
	if tag.RowsAffected() != 1 {
		return full
	}
	var recent, over bool
	if err = tx.QueryRow(ctx, `SELECT
    count(*) FILTER (WHERE phone_key=$1 AND created_at>now()-interval '60 seconds')>0,
    count(*) FILTER (WHERE phone_key=$1)>=5 OR count(*) FILTER (WHERE peer_key=$2)>=10
    FROM auth.sms_flows WHERE created_at>now()-interval '24 hours'`, ph, peer).Scan(&recent, &over); err != nil {
		return err
	}
	if over {
		return daily
	}
	if recent {
		return throttled
	}
	if _, err = tx.Exec(ctx, `INSERT INTO auth.sms_flows(digest,phone_key,peer_key,closure_binding,closure_target)
VALUES ($1,$2,$3,$4,(SELECT id FROM auth.accounts WHERE $4::bytea IS NOT NULL AND phone_key=$2))`, digest(flow), ph, peer, binding); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (s store) sentSMS(ctx context.Context, flow string) error {
	// Only close the old flow when the provider accepted the replacement.
	_, err := s.db.Exec(ctx, `WITH fresh AS (
    UPDATE auth.sms_flows SET delivered=true WHERE digest=$1 AND NOT closed AND NOT delivered
      RETURNING phone_key,created_at
  ) UPDATE auth.sms_flows f SET closed=true FROM fresh WHERE f.phone_key=fresh.phone_key
    AND f.created_at<fresh.created_at AND NOT f.closed`, digest(flow))
	return err
}

func (s store) claimSMS(ctx context.Context, phone, flow string) (int, error) {
	return s.claimBoundSMS(ctx, phone, flow, nil)
}
func (s store) claimBoundSMS(ctx context.Context, phone, flow string, binding []byte) (int, error) {
	var n int
	err := s.db.QueryRow(ctx, `UPDATE auth.sms_flows SET attempts=attempts+1,checking_until=clock_timestamp()+interval '12 seconds'
    WHERE digest=$1 AND phone_key=$2 AND delivered AND NOT closed AND attempts<5 AND closure_binding IS NOT DISTINCT FROM $3
      AND (checking_until IS NULL OR checking_until<clock_timestamp())
      AND created_at>clock_timestamp()-interval '5 minutes' RETURNING attempts`, digest(flow), s.key("phone/v1/+86"+phone), binding).Scan(&n)
	if errors.Is(err, pgx.ErrNoRows) {
		return 0, denied
	}
	return n, err
}
func (s store) endSMS(ctx context.Context, flow string, n int, success bool) error {
	tag, err := s.db.Exec(ctx, `UPDATE auth.sms_flows SET closed=$3 OR attempts>=5,checking_until=NULL
    WHERE digest=$1 AND attempts=$2 AND NOT closed AND checking_until>clock_timestamp()
    AND created_at>clock_timestamp()-interval '5 minutes'`, digest(flow), n, success)
	if err != nil {
		return err
	}
	if tag.RowsAffected() != 1 {
		return denied
	}
	return nil
}

func (a *authAPI) smsAuth(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	if a.sms == nil {
		fail(w, unavailable)
		return
	}
	if r.URL.Path == sendPath {
		var data struct {
			Phone string `json:"phone"`
		}
		if !readJSON(w, r, &data) {
			return
		}
		phone, err := normalize(data.Phone)
		if err != nil {
			problem(w, 400, "invalid_phone")
			return
		}
		flow := opaque()
		if err = a.store.reserveSMS(ctx, phone, r.Header.Get("X-Ridge-Peer"), flow); err != nil {
			fail(w, err)
			return
		}
		if err = a.sms.send(ctx, phone, flow); err != nil {
			fail(w, err)
			return
		}
		if err = a.store.sentSMS(ctx, flow); err != nil {
			fail(w, err)
			return
		}
		reply(w, 200, map[string]any{"flowId": flow, "expiresIn": 300, "resendIn": 60})
		return
	}
	var data struct {
		Flow  string `json:"flowId"`
		Phone string `json:"phone"`
		Code  string `json:"code"`
	}
	if !readJSON(w, r, &data) {
		return
	}
	phone, err := normalize(data.Phone)
	if err != nil || !validOpaque(data.Flow) || !validCode.MatchString(data.Code) {
		problem(w, 400, "invalid_request")
		return
	}
	n, err := a.store.claimSMS(ctx, phone, data.Flow)
	if err != nil {
		fail(w, err)
		return
	}
	result := a.sms.check(ctx, phone, data.Flow, data.Code)
	if err = a.store.endSMS(ctx, data.Flow, n, result == nil); err != nil {
		fail(w, err)
		return
	}
	if result != nil {
		if n >= 5 {
			problem(w, 401, "code_exhausted")
			return
		}
		fail(w, result)
		return
	}
	session, err := a.store.login(ctx, phone)
	if err != nil {
		fail(w, err)
		return
	}
	reply(w, 200, session)
}
