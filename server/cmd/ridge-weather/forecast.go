package main

import (
	"encoding/json"
	"errors"
	"math"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

var errInvalidForecast = errors.New("invalid or stale forecast")

type seriesRule struct {
	unit      string
	low, high float64
	integer   bool
}

var rules = map[string]seriesRule{
	"time":                      {"unixtime", 0, 253402300799, true},
	"temperature_2m":            {"°C", -110, 65, false},
	"weather_code":              {"wmo code", 0, 99, true},
	"precipitation_probability": {"%", 0, 100, false},
	"precipitation":             {"mm", 0, 1000, false},
	"wind_speed_10m":            {"km/h", 0, 600, false},
	"wind_direction_10m":        {"°", 0, 360, false},
	"wind_gusts_10m":            {"km/h", 0, 600, false},
	"is_day":                    {"", 0, 1, true},
}

type hourly struct {
	Zone      string                `json:"timezone"`
	Units     map[string]*string    `json:"hourly_units"`
	Values    map[string][]*float64 `json:"hourly"`
	Retrieved int64                 `json:"retrieved"`
	Issuer    string                `json:"issuer,omitempty"`
	Issued    int64                 `json:"issuedAt,omitempty"`
	Expires   int64                 `json:"expiresAt,omitempty"`
}

func normalize(data []byte, now time.Time, china bool) (forecast, error) {
	var r hourly
	bad := func() (forecast, error) { return forecast{}, errInvalidForecast }
	if !utf8.Valid(data) || json.Unmarshal(data, &r) != nil || r.Zone == "" || r.Zone == "Local" || len(r.Zone) > 80 {
		return bad()
	}
	if _, err := time.LoadLocation(r.Zone); err != nil {
		return bad()
	}
	times := r.Values["time"]
	n := len(times)
	if n < 25 || n > 28 || len(r.Values) != len(rules) || len(r.Units) != len(rules) {
		return bad()
	}
	for k, rule := range rules {
		unit := r.Units[k]
		row := r.Values[k]
		if unit == nil || *unit != rule.unit || len(row) != n {
			return bad()
		}
		for _, v := range row {
			if v == nil {
				if k == "time" {
					return bad()
				}
				continue
			}
			if *v < rule.low || *v > rule.high || rule.integer && math.Trunc(*v) != *v {
				return bad()
			}
		}
	}
	for i := 1; i < n; i++ {
		if *times[i]-*times[i-1] != 3600 {
			return bad()
		}
	}
	first := int64(*times[0])
	age := now.Unix() - first
	if age < 0 || age >= 7200 {
		return bad()
	}
	current := int(age / 3600)
	if current+24 >= n {
		return bad()
	}
	// The Android client reads snapshots at i and previous-hour rain/gust
	// totals at i+1. Keep optional holes as null; never fill them with zeros.
	complete := func(i int) bool {
		speed := r.Values["wind_speed_10m"][i]
		if r.Values["temperature_2m"][i] == nil || r.Values["precipitation"][i+1] == nil ||
			speed == nil || *speed > 0 && r.Values["wind_direction_10m"][i] == nil {
			return false
		}
		return true
	}
	for i := current; i < current+24; i++ {
		if !complete(i) {
			return bad()
		}
	}
	// Recheck the usable window on every cache hit, including shorter forecasts
	// that cease to cover 24 hours at the next hour boundary.
	until := min(now.Unix()+1200, first+7200, first+int64(n-24)*3600)
	if current == 0 && n > 25 && !complete(24) {
		until = min(until, first+3600)
	}
	if china {
		if strings.ContainsFunc(r.Issuer, func(c rune) bool {
			return unicode.IsControl(c) || unicode.In(c, unicode.Cf, unicode.Zl, unicode.Zp) || c == utf8.RuneError
		}) {
			return bad()
		}
		r.Issuer = strings.TrimSpace(r.Issuer)
		if r.Issuer == "" || utf8.RuneCountInString(r.Issuer) > 60 || r.Issued <= now.Unix()-21600 ||
			r.Issued > now.Unix() || r.Expires <= now.Unix() || r.Expires > r.Issued+86400 {
			return bad()
		}
		until = min(until, r.Issued+21600, r.Expires)
	} else {
		r.Issuer, r.Issued, r.Expires = "", 0, 0
	}
	r.Retrieved = now.Unix()
	clean, err := json.Marshal(r)
	if err != nil || len(clean) > maxResponse {
		return bad()
	}
	return forecast{clean, time.Unix(until, 0)}, nil
}
