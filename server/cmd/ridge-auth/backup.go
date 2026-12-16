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
var backupConflict = errors.New("record conflict")

func reportSum(b []byte) string {
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

var backupMalformed = errors.New("malformed track")

type backupRequest struct {
	v2         bool
	RecordID   string `json:"recordId,omitempty"`
	Report     []byte `json:"report,omitempty"`
	ReportHash string `json:"reportSha256,omitempty"`
	Action     string `json:"action"`
	ID         string `json:"id,omitempty"`
	Packet     []byte `json:"packet,omitempty"`
	Checksum   string `json:"sha256,omitempty"`
	Consent    bool   `json:"confirmed,omitempty"`
}
type backupInfo struct {
	RecordID    string `json:"recordId,omitempty"`
	ReportHash  string `json:"reportSha256,omitempty"`
	ReportBytes int    `json:"reportBytes,omitempty"`
	ID          string `json:"id"`
	Started     int64  `json:"startMs"`
	Distance    int64  `json:"distanceMm"`
	Samples     int    `json:"samples"`
	Hash        string `json:"sha256"`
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
	in.v2 = r.URL.Path == reportPath
	if in.Action == "put" && !a.canWrite(w, r, "cloudBackup") {
		return
	}
	result, err := a.store.backupAction(ctx, user.ID, in)
	switch {
	case errors.Is(err, backupMalformed):
		problem(w, 400, "invalid_track")
	case errors.Is(err, backupConflict):
		problem(w, 409, "record_conflict")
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
	if in.v2 && in.Action == "put" {
		if !validReport(in) {
			return nil, backupMalformed
		}
	} else if in.RecordID != "" || in.Report != nil || in.ReportHash != "" {
		return nil, backupMalformed
	}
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
		rows, err := tx.Query(ctx, `SELECT coalesce(record_key::text,''),coalesce(encode(sha256(report),'hex'),''),coalesce(octet_length(report),0),
            id::text,started_ms,distance_mm,samples,encode(checksum,'hex')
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
		if !in.v2 {
			for i := range items {
				items[i].RecordID = ""
				items[i].ReportHash = ""
				items[i].ReportBytes = 0
			}
		}
		result = map[string]any{"items": items}
	case "get":
		var p, report []byte
		var record string
		var hash string
		err = tx.QueryRow(ctx, `SELECT packet,encode(checksum,'hex'),coalesce(record_key::text,''),report FROM rides_private.tracks
            WHERE rider=$1 AND id=$2`, uid, in.ID).Scan(&p, &hash, &record, &report)
		if err != nil {
			return nil, err
		}
		data := map[string]any{"id": in.ID, "packet": p, "sha256": hash}
		if in.v2 && report != nil {
			data["recordId"] = record
			data["report"] = report
			data["reportSha256"] = reportSum(report)
		}
		result = data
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
		err = tx.QueryRow(ctx, `SELECT count(*),coalesce(sum(octet_length(packet)+coalesce(octet_length(report),0)),0),
            coalesce(max(id::text) FILTER(WHERE checksum=decode($2,'hex')),'')
            FROM rides_private.tracks WHERE rider=$1`, uid, in.Checksum).Scan(&count, &used, &meta.ID)
		if err != nil {
			return nil, err
		}
		if in.v2 {
			var conflict bool
			err = tx.QueryRow(ctx, `SELECT EXISTS(SELECT 1 FROM rides_private.tracks WHERE rider=$1 AND record_key=$2 AND checksum<>decode($3,'hex'))`, uid, in.RecordID, in.Checksum).Scan(&conflict)
			if err != nil {
				return nil, err
			}
			if conflict {
				return nil, backupConflict
			}
		}
		if meta.ID == "" {
			if count >= backupLimit || used+len(in.Packet)+len(in.Report) > backupBytes {
				return nil, backupQuota
			}
			err = tx.QueryRow(ctx, `INSERT INTO rides_private.tracks(rider,started_ms,distance_mm,samples,packet,checksum,record_key,report)
                 VALUES ($1,$2,$3,$4,$5,decode($6,'hex'),NULLIF($7,'')::uuid,$8) RETURNING id::text`,
				uid, meta.Started, meta.Distance, meta.Samples, in.Packet, in.Checksum, in.RecordID, in.Report).Scan(&meta.ID)
			if err != nil {
				return nil, err
			}
		} else if in.v2 {
			var old []byte
			err = tx.QueryRow(ctx, `SELECT report FROM rides_private.tracks WHERE rider=$1 AND id=$2 FOR UPDATE`, uid, meta.ID).Scan(&old)
			if err != nil {
				return nil, err
			}
			if old == nil {
				if used+len(in.Report) > backupBytes {
					return nil, backupQuota
				}
				if _, err = tx.Exec(ctx, `UPDATE rides_private.tracks SET report=$1,record_key=$2 WHERE rider=$3 AND id=$4`, in.Report, in.RecordID, uid, meta.ID); err != nil {
					return nil, err
				}
			} else if reportSum(old) != in.ReportHash {
				return nil, backupConflict
			}
		}
		if in.v2 {
			meta.ReportHash = in.ReportHash
			meta.ReportBytes = len(in.Report)
			if err = tx.QueryRow(ctx, `SELECT record_key::text FROM rides_private.tracks WHERE rider=$1 AND id=$2`, uid, meta.ID).Scan(&meta.RecordID); err != nil {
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
