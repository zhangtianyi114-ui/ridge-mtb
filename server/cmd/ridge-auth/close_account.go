package main

import (
	"context"
	"net/http"
	"strings"
	"time"
)

const closeAccountPath = "/v1/auth/account/close"
const closePagePath = "/account-delete"

type closeInput struct {
	Action  string `json:"action"`
	Phone   string `json:"phone"`
	Flow    string `json:"flowId"`
	Code    string `json:"code"`
	Proof   string `json:"verifyToken"`
	Ticket  string `json:"ticket"`
	Confirm string `json:"confirm"`
}

func (in closeInput) valid(app bool) bool {
	switch in.Action {
	case "send":
		return mobile.MatchString(in.Phone) && in == (closeInput{Action: in.Action, Phone: in.Phone})
	case "verify":
		return mobile.MatchString(in.Phone) && validOpaque(in.Flow) && validCode.MatchString(in.Code) &&
			in == (closeInput{Action: in.Action, Phone: in.Phone, Flow: in.Flow, Code: in.Code})
	case "carrier/start":
		return app && in == (closeInput{Action: in.Action})
	case "carrier/verify":
		return app && validOpaque(in.Flow) && validProof(in.Proof) &&
			in == (closeInput{Action: in.Action, Flow: in.Flow, Proof: in.Proof})
	case "confirm":
		return in.Confirm == "注销账号" && validOpaque(in.Ticket) && in == (closeInput{Action: in.Action, Ticket: in.Ticket, Confirm: in.Confirm})
	}
	return false
}

// In the app the verified number must belong to the active session. On the
// web only an SMS challenge issued for this account can grant a ticket. No
// login, automatic registration, or caller-specified account id is involved.
func (s store) issueCloseTicket(ctx context.Context, login []byte, phone, smsFlow string) (string, error) {
	ticket := opaque()
	var flow []byte
	if smsFlow != "" {
		flow = digest(smsFlow)
	}
	if flow == nil && login == nil {
		return "", denied
	}
	tag, err := s.db.Exec(ctx, `INSERT INTO auth.close_tickets(digest,rider,session_digest)
       SELECT $1,a.id,$2 FROM auth.accounts a WHERE a.phone_key=$3
       AND ($2::bytea IS NULL OR EXISTS(SELECT FROM auth.sessions s
         WHERE s.digest=$2 AND s.account_id=a.id AND s.expires_at>clock_timestamp()))
       AND ($4::bytea IS NULL OR EXISTS(SELECT FROM auth.sms_flows f
         WHERE f.digest=$4 AND f.closure_target=a.id AND f.closed AND f.delivered
             AND f.created_at>clock_timestamp()-interval '5 minutes'))`, digest(ticket), login, s.key("phone/v1/+86"+phone), flow)
	if err != nil {
		return "", err
	}
	if tag.RowsAffected() != 1 {
		return "", denied
	}
	return ticket, nil
}

func (a *authAPI) closeAccount(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	// No cookies or ambient credentials. Browser requests are same-origin,
	// use JSON and are not granted cross-origin access.
	if origin := r.Header.Get("Origin"); origin != "" && origin != "https://trails.maplezhang.top" {
		problem(w, 403, "invalid_origin")
		return
	}
	var token string
	var login []byte
	if h := r.Header.Values("Authorization"); len(h) > 0 {
		var ok bool
		token, ok = strings.CutPrefix(h[0], "Bearer ")
		if len(h) != 1 || !ok || !validOpaque(token) {
			fail(w, denied)
			return
		}
		if _, err := a.store.current(ctx, token); err != nil {
			fail(w, err)
			return
		}
		login = digest(token)
	}
	var in closeInput
	if !readJSON(w, r, &in) {
		return
	}
	if !in.valid(login != nil) {
		problem(w, 400, "invalid_request")
		return
	}
	binding := a.store.key("close/v1/" + token)
	ip := r.Header.Get("X-Ridge-Peer")
	if in.Action == "confirm" {
		var removed bool
		err := a.store.db.QueryRow(ctx, "SELECT auth.close_account($1,$2)", digest(in.Ticket), login).Scan(&removed)
		if err != nil {
			fail(w, err)
			return
		}
		if !removed {
			fail(w, denied)
			return
		}
		reply(w, 200, map[string]bool{"deleted": true})
		return
	}
	send := in.Action == "send" || in.Action == "carrier/start"
	budget := checkPath
	if send {
		budget = sendPath
	}
	if !a.limiter.allowed(ip, budget, time.Now()) {
		fail(w, throttled)
		return
	}
	var smsFlow string
	var phone string
	if in.Action == "send" || in.Action == "verify" {
		if a.sms == nil {
			fail(w, unavailable)
			return
		}
		phone = in.Phone
		if send {
			flow := opaque()
			if err := a.store.reserveBoundSMS(ctx, phone, ip, flow, binding); err != nil {
				fail(w, err)
				return
			}
			if err := a.sms.send(ctx, phone, flow); err != nil {
				fail(w, err)
				return
			}
			if err := a.store.sentSMS(ctx, flow); err != nil {
				fail(w, err)
				return
			}
			reply(w, 200, map[string]any{"flowId": flow, "expiresIn": 300, "resendIn": 60})
			return
		}
		smsFlow = in.Flow
		n, err := a.store.claimBoundSMS(ctx, phone, in.Flow, binding)
		if err != nil {
			fail(w, err)
			return
		}
		result := a.sms.check(ctx, phone, in.Flow, in.Code)
		if err = a.store.endSMS(ctx, in.Flow, n, result == nil); err != nil {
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
	} else {
		if a.provider == nil {
			fail(w, unavailable)
			return
		}
		if send {
			flow := opaque()
			if err := a.store.reserveBound(ctx, flow, binding); err != nil {
				fail(w, err)
				return
			}
			sdkToken, err := a.provider.issue(ctx)
			if err != nil {
				fail(w, err)
				return
			}
			reply(w, 200, map[string]any{"flowId": flow, "authToken": sdkToken, "expiresIn": 900})
			return
		}
		if err := a.store.consumeBound(ctx, in.Flow, in.Proof, binding); err != nil {
			fail(w, err)
			return
		}
		verified, err := a.provider.verify(ctx, in.Proof)
		if err != nil {
			fail(w, err)
			return
		}
		phone, err = normalize(verified)
		if err != nil {
			fail(w, err)
			return
		}
	}
	ticket, err := a.store.issueCloseTicket(ctx, login, phone, smsFlow)
	if err == denied {
		problem(w, 403, "account_mismatch")
		return
	}
	if err != nil {
		fail(w, err)
		return
	}
	reply(w, 200, map[string]any{"ticket": ticket, "expiresIn": 300, "lastFour": phone[7:]})
}
