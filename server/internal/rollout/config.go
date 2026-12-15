// Package rollout defines the complete remote control surface. There are no
// arbitrary URLs, executable payloads or controls over GPS and local records.
package rollout

import (
	"context"
	"fmt"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"regexp"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

type Features struct {
	Publishing   bool `json:"publishing"`
	TeamCreation bool `json:"teamCreation"`
	CloudBackup  bool `json:"cloudBackup"`
	Weather      bool `json:"weather"`
}
type Update struct {
	Code    int    `json:"code"`
	Name    string `json:"name"`
	Minimum int    `json:"minimum"`
	URL     string `json:"url"`
	Notes   string `json:"notes"`
}
type Config struct {
	Revision    int64     `json:"revision"`
	Channel     string    `json:"channel"`
	TTL         int       `json:"ttlSeconds"`
	Notice      string    `json:"notice"`
	Features    Features  `json:"features"`
	Update      Update    `json:"update"`
	PublishedAt time.Time `json:"publishedAt"`
}

func Channel(s string) bool { return s == "preview" || s == "play" || s == "china" }

var name = regexp.MustCompile(`^(0|[1-9][0-9]{0,3})[.](0|[1-9][0-9]{0,3})[.](0|[1-9][0-9]{0,3})$`)
var gallery = regexp.MustCompile(`^https://appgallery[.]huawei[.]com/app/C[0-9]{1,20}$`)

func printable(s string, n int) bool {
	return utf8.ValidString(s) && utf8.RuneCountInString(s) <= n && !strings.ContainsFunc(s, func(c rune) bool {
		return c == utf8.RuneError || (unicode.IsControl(c) && c != '\n') || c >= 0x202a && c <= 0x202e || c >= 0x2066 && c <= 0x2069
	})
}
func (c Config) Valid() bool {
	u := c.Update
	if !Channel(c.Channel) || c.Revision < 1 || c.TTL != 3600 || !printable(c.Notice, 160) || !printable(u.Notes, 600) ||
		!name.MatchString(u.Name) || u.Code < 1 || u.Code > 2100000000 || u.Minimum < 0 || u.Minimum > u.Code {
		return false
	}
	if u.URL == "" {
		return u.Minimum == 0
	}
	switch c.Channel {
	case "preview":
		return u.URL == fmt.Sprintf("https://trails.maplezhang.top/releases/ridge-%d.apk", u.Code)
	case "china":
		return gallery.MatchString(u.URL)
	case "play":
		return u.URL == "https://play.google.com/store/apps/details?id=cn.ridge.mtb"
	}
	return false
}

const Fields = `revision,channel,notice,publishing,team_creation,cloud_backup,weather,code,name,minimum,url,notes,published_at`

func Read(row pgx.Row) (Config, error) {
	c := Config{TTL: 3600}
	f, u := &c.Features, &c.Update
	err := row.Scan(&c.Revision, &c.Channel, &c.Notice, &f.Publishing, &f.TeamCreation, &f.CloudBackup, &f.Weather, &u.Code, &u.Name, &u.Minimum, &u.URL, &u.Notes, &c.PublishedAt)
	return c, err
}
func Latest(ctx context.Context, db *pgxpool.Pool, channel string) (Config, error) {
	return Read(db.QueryRow(ctx, "SELECT "+Fields+" FROM ops.latest WHERE channel=$1", channel))
}
