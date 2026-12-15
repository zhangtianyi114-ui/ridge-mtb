package main

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"strings"

	"github.com/jackc/pgx/v5"
)

const (
	backupPath  = "/v1/rides/backup"
	backupLimit = 32
	backupBytes = 16 << 20
	backupBody  = 2 << 20
)

// Only two simultaneous large encodes/decodes in the login process. No raw
// tracks, checksums, or coordinates are included in logs or error messages.
var backupSlots = make(chan struct{}, 2)
var backupQuota = errors.New("backup quota")
var backupMalformed = errors.New("malformed track")

type backupRequest struct {
	Action   string `json:"action"`
	ID       string `json:"id,omitempty"`
	Packet   []byte `json:"packet,omitempty"`
	Checksum string `json:"sha256,omitempty"`
	Consent  bool   `json:"confirmed,omitempty"`
}
type backupInfo struct {
	ID       string `json:"id"`
	Started  int64  `json:"startMs"`
	Distance int64  `json:"distanceMm"`
	Samples  int    `json:"samples"`
	Hash     string `json:"sha256"`
}

// RGT1, UTC start ms, millimetres, count. Each 21-byte point is latitude and
// longitude in 1e-7 degrees, altitude in cm or INT_MIN, UTC ms, segment bit.
// Explicit fields keep photos, names, device metadata and GPX markup out.
func parseBackup(p []byte) (backupInfo, bool) {
	var m backupInfo
	if len(p) < 24 || string(p[:4]) != "RGT1" {
		return m, false
	}
	be := binary.BigEndian
	m.Started = int64(be.Uint64(p[4:]))
	m.Distance = int64(be.Uint64(p[12:]))
	m.Samples = int(be.Uint32(p[20:]))
	const maxTime = 4102444800000
	if m.Started <= 0 || m.Started >= maxTime || m.Distance < 0 || m.Distance > 10000000000 ||
		m.Samples < 2 || m.Samples > 50000 || len(p) != 24+21*m.Samples {
		return m, false
	}
	for pos := 24; pos < len(p); pos += 21 {
		row := p[pos : pos+21]
		lat, lon, alt := int32(be.Uint32(row)), int32(be.Uint32(row[4:])), int32(be.Uint32(row[8:]))
		at := int64(be.Uint64(row[12:]))
		if lat < -900000000 || lat > 900000000 || lon < -1800000000 || lon > 1800000000 ||
			(alt != -2147483648 && (alt < -1200000 || alt > 1000000)) ||
			at <= 0 || at >= maxTime || row[20] > 1 || (pos == 24 && row[20] != 1) {
			return m, false
		}
	}
	sum := sha256.Sum256(p)
	m.Hash = hex.EncodeToString(sum[:])
	return m, true
}

func (a *authAPI) backup(w http.ResponseWriter, r *http.Request) {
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
	typ, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || typ != "application/json" {
		problem(w, 415, "json_required")
		return
	}
	if r.ContentLength > backupBody {
		problem(w, 413, "too_large")
		return
	}
	select {
	case backupSlots <- struct{}{}:
		defer func() { <-backupSlots }()
	default:
		fail(w, throttled)
		return
	}
	var in backupRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, backupBody))
	dec.DisallowUnknownFields()
	if dec.Decode(&in) != nil || dec.Decode(new(any)) != io.EOF {
		problem(w, 400, "invalid_request")
		return
	}
	if in.Action == "put" && !a.canWrite(w, r, "cloudBackup") {
		return
	}
	result, err := a.store.backupAction(ctx, user.ID, in)
	switch {
	case errors.Is(err, backupMalformed):
		problem(w, 400, "invalid_track")
	case errors.Is(err, backupQuota):
		problem(w, 409, "quota")
	case errors.Is(err, pgx.ErrNoRows):
		problem(w, 404, "missing_track")
	case err != nil:
		fail(w, err)
	default:
		reply(w, 200, result)
	}
}

func (s store) backupAction(ctx context.Context, uid string, in backupRequest) (any, error) {
	var meta backupInfo
	if in.Action != "put" && (in.Packet != nil || in.Checksum != "") {
		return nil, backupMalformed
	}
	switch in.Action {
	case "list":
		if in.ID != "" || in.Consent {
			return nil, backupMalformed
		}
	case "get", "delete":
		if !clientID.MatchString(in.ID) || in.Consent != (in.Action == "delete") {
			return nil, backupMalformed
		}
	case "put":
		var ok bool
		meta, ok = parseBackup(in.Packet)
		if !ok || !in.Consent || in.ID != "" || meta.Hash != in.Checksum {
			return nil, backupMalformed
		}
	default:
		return nil, backupMalformed
	}
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback(ctx)
	// SET LOCAL scopes the RLS identity to this transaction, even when the
	// pool reuses the same connection for a different person.
	if _, err = tx.Exec(ctx, "SELECT set_config('ridge.backup_owner',$1,true)", uid); err != nil {
		return nil, err
	}
	var result any
	switch in.Action {
	case "list":
		rows, err := tx.Query(ctx, `SELECT id::text,started_ms,distance_mm,samples,encode(checksum,'hex')
            FROM rides_private.tracks WHERE rider=$1 ORDER BY started_ms DESC, id`, uid)
		if err != nil {
			return nil, err
		}
		items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[backupInfo])
		if err != nil {
			return nil, err
		}
		if items == nil {
			items = []backupInfo{}
		}
		result = map[string]any{"items": items}
	case "get":
		var p []byte
		var hash string
		err = tx.QueryRow(ctx, `SELECT packet,encode(checksum,'hex') FROM rides_private.tracks
            WHERE rider=$1 AND id=$2`, uid, in.ID).Scan(&p, &hash)
		if err != nil {
			return nil, err
		}
		result = map[string]any{"id": in.ID, "packet": p, "sha256": hash}
	case "delete":
		var removed string
		err = tx.QueryRow(ctx, `DELETE FROM rides_private.tracks WHERE rider=$1 AND id=$2 RETURNING id::text`, uid, in.ID).Scan(&removed)
		if err != nil {
			return nil, err
		}
		result = map[string]string{"id": removed}
	case "put":
		// Serialize each rider's quota check with insertion, including
		// concurrent uploads from a second device. Retries are free.
		if _, err = tx.Exec(ctx, "SELECT pg_advisory_xact_lock(hashtextextended($1,76))", uid); err != nil {
			return nil, err
		}
		var count, used int
		err = tx.QueryRow(ctx, `SELECT count(*),coalesce(sum(octet_length(packet)),0),
            coalesce(max(id::text) FILTER(WHERE checksum=decode($2,'hex')),'')
            FROM rides_private.tracks WHERE rider=$1`, uid, in.Checksum).Scan(&count, &used, &meta.ID)
		if err != nil {
			return nil, err
		}
		if meta.ID == "" {
			if count >= backupLimit || used+len(in.Packet) > backupBytes {
				return nil, backupQuota
			}
			err = tx.QueryRow(ctx, `INSERT INTO rides_private.tracks(rider,started_ms,distance_mm,samples,packet,checksum)
                VALUES ($1,$2,$3,$4,$5,decode($6,'hex')) RETURNING id::text`, uid, meta.Started, meta.Distance, meta.Samples, in.Packet, in.Checksum).Scan(&meta.ID)
			if err != nil {
				return nil, err
			}
		}
		result = meta
	}
	if err = tx.Commit(ctx); err != nil {
		return nil, err
	}
	return result, nil
}
