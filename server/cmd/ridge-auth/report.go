package main

import (
	"bytes"
	"encoding/json"
	"io"
	"strings"
	"unicode/utf8"
)

const reportPath = "/v2/rides/backup"

// Only the completed ride summary and splits belong in this extension.
// Raw photos, paths, account and sensor metadata are never accepted.
type rideReport struct {
	Duration    *int64
	Ascent, Top *float64
	Stats       struct {
		Mode, Bike                         string
		Auto, Metrics, Elevation, Distance bool
		Down                               float64
		Moving, Elapsed                    int64
		Laps                               []struct {
			From, To         int64
			A, B, Down, Top  float64
			Auto, Continuous bool
			Prior            int64
			Path             []float64
		}
	}
}

func validReport(in backupRequest) bool {
	if !clientID.MatchString(in.RecordID) || len(in.Report) == 0 || len(in.Report) > 262144 ||
		!utf8.Valid(in.Report) || in.ReportHash != reportSum(in.Report) {
		return false
	}
	var r rideReport
	dec := json.NewDecoder(bytes.NewReader(in.Report))
	dec.DisallowUnknownFields()
	if dec.Decode(&r) != nil || dec.Decode(new(any)) != io.EOF || r.Duration == nil || r.Ascent == nil || r.Top == nil {
		return false
	}
	s := r.Stats
	switch s.Mode {
	case "FREE", "XC", "TRAIL", "ENDURO", "DH", "FR", "ROAD", "LEISURE", "COMMUTE", "TOUR":
	default:
		return false
	}
	if strings.TrimSpace(s.Bike) == "" || utf8.RuneCountInString(s.Bike) > 64 ||
		strings.ContainsAny(s.Bike, "\x00\r\n") || *r.Duration < 0 || *r.Duration > 31536000000 ||
		*r.Ascent < 0 || *r.Ascent > 1e7 || *r.Top < 0 || *r.Top > 1000 || s.Down < 0 || s.Down > 1e7 ||
		s.Moving < 0 || s.Moving > *r.Duration || s.Elapsed < *r.Duration || len(s.Laps) > 1024 {
		return false
	}
	for _, l := range s.Laps {
		if l.From < 0 || l.To < l.From || l.To > *r.Duration || l.A < 0 || l.B < l.A || l.B > 1e7 ||
			l.Down < 0 || l.Top < 0 || l.Prior < 0 || (len(l.Path) != 0 && len(l.Path) != 18) {
			return false
		}
		for i, x := range l.Path {
			if x < -180 || x > 180 || i%2 == 0 && (x < -90 || x > 90) {
				return false
			}
		}
	}
	return true
}
