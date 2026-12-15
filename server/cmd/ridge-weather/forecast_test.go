package main

import (
	"bytes"
	"encoding/json"
	"strings"
	"testing"
	"time"
)

var testTime = time.Unix(1797249600, 0).UTC()

func sample(hours int) hourly {
	r := hourly{Zone: "Asia/Shanghai", Units: map[string]*string{}, Values: map[string][]*float64{}, Issuer: "合成测试台", Issued: testTime.Unix() - 600, Expires: testTime.Unix() + 3600}
	for k, rule := range rules {
		unit := rule.unit
		r.Units[k] = &unit
		vals := make([]*float64, hours)
		for i := range vals {
			n := float64(1)
			if k == "time" {
				n = float64(testTime.Unix() + int64(i)*3600)
			}
			vals[i] = &n
		}
		r.Values[k] = vals
	}
	return r
}
func encode(r hourly) []byte {
	data, err := json.Marshal(r)
	if err != nil {
		panic(err)
	}
	return data
}
func ptr(n float64) *float64 { return &n }

func TestSeriesIntegrity(t *testing.T) {
	for k := range rules {
		t.Run(k, func(t *testing.T) {
			for i, alter := range []func(*hourly){
				func(r *hourly) { delete(r.Units, k) },
				func(r *hourly) { r.Units[k] = nil },
				func(r *hourly) { delete(r.Values, k) },
				func(r *hourly) { r.Values[k] = r.Values[k][:27] },
				func(r *hourly) { r.Values[k][1] = ptr(rules[k].high + 1) },
				func(r *hourly) { r.Values[k][1] = ptr(rules[k].low - 1) },
			} {
				r := sample(28)
				alter(&r)
				if _, err := normalize(encode(r), testTime, true); err == nil {
					t.Errorf("invalid series accepted, case %d", i)
				}
			}
		})
	}
	for _, key := range []string{"is_day", "weather_code", "time"} {
		r := sample(28)
		r.Values[key][5] = ptr(.5)
		if _, e := normalize(encode(r), testTime, false); e == nil {
			t.Error("non-integral", key)
		}
	}
	for _, key := range []string{"time", "temperature_2m", "wind_speed_10m", "wind_direction_10m", "precipitation"} {
		r := sample(28)
		i := 23
		if key == "precipitation" {
			i++
		}
		r.Values[key][i] = nil
		if _, e := normalize(encode(r), testTime, false); e == nil {
			t.Error("incomplete", key)
		}
	}
	r := sample(28)
	r.Values["wind_speed_10m"][0] = ptr(0)
	r.Values["wind_direction_10m"][0] = nil
	r.Values["temperature_2m"][0] = ptr(-15.2)
	r.Values["precipitation"][0] = nil
	r.Values["precipitation"][1] = ptr(2.3)
	r.Values["precipitation_probability"][1] = nil
	r.Values["wind_gusts_10m"][1] = ptr(67)
	got, err := normalize(encode(r), testTime, false)
	var result hourly
	if err != nil || json.Unmarshal(got.body, &result) != nil || result.Values["precipitation_probability"][1] != nil ||
		*result.Values["precipitation"][1] != 2.3 || *result.Values["wind_gusts_10m"][1] != 67 ||
		*result.Values["temperature_2m"][0] != -15.2 || result.Values["wind_direction_10m"][0] != nil ||
		bytes.Contains(got.body, []byte("issuer")) || result.Issued != 0 || result.Expires != 0 {
		t.Fatal("wrong values or metadata")
	}
}

func TestDomesticFreshness(t *testing.T) {
	r := sample(28)
	for _, text := range []string{"", "  ", "\u202a测试", "台\n站", "台\u0000", "台\u200b站", strings.Repeat("甲", 61)} {
		r.Issuer = text
		if _, err := normalize(encode(r), testTime, true); err == nil {
			t.Error("invalid issuer")
		}
	}
	r.Issuer = " " + strings.Repeat("甲", 60) + " "
	r.Retrieved = 500
	got, err := normalize(encode(r), testTime, true)
	var out hourly
	if err != nil || json.Unmarshal(got.body, &out) != nil || out.Issuer != strings.TrimSpace(r.Issuer) ||
		out.Retrieved != testTime.Unix() || out.Issued != r.Issued || out.Expires != r.Expires {
		t.Fatal("invalid domestic projection")
	}
	for _, test := range []struct{ issued, expires, until int64 }{
		{-21600, 1, 0}, {-21601, 1, 0}, {1, 100, 0}, {-10, -1, 0}, {-10, 0, 0}, {-1, 86400, 0},
		{-21599, 600, 1}, {0, 86400, 1200}, {-600, 30, 30}, {-30, 1800, 1200},
	} {
		r.Issued = testTime.Unix() + test.issued
		r.Expires = testTime.Unix() + test.expires
		f, e := normalize(encode(r), testTime, true)
		if test.until == 0 {
			if e == nil {
				t.Error("invalid publication accepted", test)
			}
		} else if e != nil || f.until.Unix() != testTime.Unix()+test.until {
			t.Error("wrong expiration", test)
		}
	}
}

func TestForecastWindow(t *testing.T) {
	for _, b := range []struct{ hours, offset, ttl int }{
		{24, 0, 0}, {29, 0, 0}, {25, -1, 0}, {25, 0, 1200}, {25, 3599, 1}, {25, 3600, 0},
		{26, 3600, 1200}, {28, 7199, 1}, {28, 7200, 0},
	} {
		now := testTime.Add(time.Duration(b.offset) * time.Second)
		got, e := normalize(encode(sample(b.hours)), now, false)
		if b.ttl == 0 {
			if e == nil {
				t.Error("unusable window accepted", b)
			}
		} else if e != nil || got.until.Sub(now) != time.Duration(b.ttl)*time.Second {
			t.Error("window expiry", b)
		}
	}
	r := sample(28)
	r.Values["time"][1] = ptr(*r.Values["time"][1] + 1)
	if _, err := normalize(encode(r), testTime, false); err == nil {
		t.Fatal("time discontinuity")
	}
	r = sample(28)
	r.Values["precipitation"][25] = nil
	// Next hour has insufficient data. The cache must not cross that boundary.
	got, err := normalize(encode(r), testTime.Add(3450*time.Second), true)
	if err != nil || got.until.Unix() != testTime.Unix()+3600 {
		t.Error("cached past last complete hour")
	}
}
