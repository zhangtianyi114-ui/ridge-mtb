#!/usr/bin/env bash
# Add one proxy namespace with a validated, graceful reload. Do not replace live files on drift.
set -euo pipefail
cd /etc/caddy
test "$(id -u)" = 0
test -s "$1"
test ! -e ridge-lab.caddy
test "$(grep -c 'import /etc/caddy/ridge-auth.caddy' ridge.caddy)" = 1
test "$(grep -c '^import /etc/caddy/ridge.caddy$' Caddyfile)" = 1
curl -fsS --unix-socket /run/ridge-lab.sock http://localhost/readyz
health(){
    curl -fsS --max-time 5 --resolve trails.maplezhang.top:443:127.0.0.1 "https://trails.maplezhang.top/$1"
}
health health
before=$(systemctl show caddy --value -p ActiveEnterTimestampMonotonic)
snapshot=$(mktemp -d /etc/caddy/.ridge-lab.XXXXXXXX)
cp -p ridge.caddy "$snapshot/before"
cp -p Caddyfile "$snapshot/Caddyfile"
install -m 0644 "$1" "$snapshot/ridge-lab.caddy"
canonical(){ python3 -c 'import json,sys; print(json.dumps(json.load(sys.stdin),sort_keys=True))'; }
check_current(){
    caddy adapt --config Caddyfile 2>/dev/null | canonical >"$snapshot/disk"
    curl -fsS --unix-socket /run/caddy-admin/admin.sock http://localhost/config/ | canonical >"$snapshot/live"
    cmp --silent "$snapshot/disk" "$snapshot/live"
}
check_current
cleanup(){
    if [[ -e "$snapshot/changed" ]] && cmp --silent ridge.caddy "$snapshot/next"; then
        cp -p "$snapshot/before" "$snapshot/revert"
        mv -T "$snapshot/revert" ridge.caddy
        systemctl reload caddy
        rm -f ridge-lab.caddy
    elif [[ ! -e "$snapshot/changed" ]]; then
        rm -f ridge-lab.caddy
    fi
}
install -m 0644 "$snapshot/ridge-lab.caddy" ridge-lab.caddy
trap cleanup EXIT
sed '/import \/etc\/caddy\/ridge-auth.caddy/i\    import /etc/caddy/ridge-lab.caddy' "$snapshot/before" >"$snapshot/next"
sed "s@^import /etc/caddy/ridge.caddy\$@import $snapshot/next@" "$snapshot/Caddyfile" >"$snapshot/candidate"
caddy validate --config "$snapshot/candidate" --adapter caddyfile >"$snapshot/validation" 2>&1
check_current
cmp --silent "$snapshot/before" ridge.caddy
cmp --silent "$snapshot/Caddyfile" Caddyfile
install -m 0644 "$snapshot/next" "$snapshot/swap"
touch "$snapshot/changed"
mv -T "$snapshot/swap" ridge.caddy
systemctl reload caddy
health ridge-lab/readyz
health health
curl -fsS --max-time 5 --unix-socket /run/ridge-auth.sock http://localhost/readyz
test "$(systemctl show caddy --value -p ActiveEnterTimestampMonotonic)" = "$before"
trap - EXIT
rm -f "$snapshot/live" "$snapshot/disk" "$snapshot/validation" "$snapshot/Caddyfile" "$snapshot/candidate"
printf 'Saved original site in %s/before\n' "$snapshot"
