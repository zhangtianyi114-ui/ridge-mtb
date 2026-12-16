#!/bin/bash
# Requires an unprivileged user, Go and PostgreSQL 16 tools in PATH.
set -Eeuo pipefail
cd "$(dirname "$0")/.."
umask 077
test "$(id -u)" -ne 0
for command in go initdb pg_ctl psql; do command -v "$command" >/dev/null; done
base="$(mktemp -d /tmp/ridge-pg.XXXXXXXX)"
export PGDATA="$base/data" PGPORT=55187 PGHOST="$base" PGUSER="$(id -un)" PGDATABASE=postgres
unset PGSERVICE PGSERVICEFILE PGOPTIONS PGHOSTADDR PGSSLMODE PGUSERADDR PGPASSFILE PGPASSWORD
cleanup() {
    if [[ -e "$PGDATA/postmaster.pid" ]]; then pg_ctl -D "$PGDATA" -m fast -w stop >/dev/null || return; fi
    if [[ "$base" == /tmp/ridge-pg.???????? ]]; then rm -rf -- "$base"; fi
}
trap cleanup EXIT
initdb -D "$PGDATA" --encoding=UTF8 --locale=C --auth-host=reject --auth-local=peer --no-instructions >/dev/null
pg_ctl -D "$PGDATA" -l "$base/postgres.log" -o "-c listen_addresses='' -k $PGHOST -p $PGPORT -c jit=off -c shared_buffers=32MB" -w start
test "$(psql -XAt -c 'SHOW data_directory')" = "$PGDATA"
psql -X -v ON_ERROR_STOP=1 -f deploy/01-bootstrap.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/02-auth.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/03-sms.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/04-club.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/05-teams.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/06-backup.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/07-club-photo.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/08-club-post.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/09-profiles.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/10-control.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/11-account.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/12-park.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/13-reports.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/14-submissions.sql
for db in ridge_local ridge_safety ridge_dashboard ridge_control ridge_park ridge_android; do
    psql -X -v ON_ERROR_STOP=1 -c "CREATE DATABASE $db TEMPLATE ridge"
done
psql -X -v ON_ERROR_STOP=1 -d ridge_local -f tests/fixture.sql
export RIDGE_TEST_DSN="host=$PGHOST port=$PGPORT dbname=ridge_local user=$PGUSER sslmode=disable options='-c role=ridge_api'"
export RIDGE_AUTH_TEST_DSN="host=$PGHOST port=$PGPORT dbname=ridge_local user=$PGUSER sslmode=disable options='-c role=ridge_auth'"
export RIDGE_ANDROID_TEST_DSN="${RIDGE_AUTH_TEST_DSN/ridge_local/ridge_android}"
export RIDGE_USER_TEST_DSN="host=$PGHOST port=$PGPORT dbname=ridge_local user=$PGUSER sslmode=disable"
export RIDGE_SAFETY_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_safety}"
export RIDGE_CONTROL_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_control}"
export RIDGE_DASH_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_dashboard}"
export RIDGE_PARK_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_park}"
export RIDGE_CONSOLE_TEST_DSN="$RIDGE_DASH_TEST_DSN options='-c role=ridge_console'"
go vet ./...
go test -race -cover -count=1 -v ./...
# Run both rollback paths in the disposable template only, after cloning ridge_local.
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/05-teams-rollback-empty.sql
test "$(psql -XAt -d ridge -c "SELECT to_regnamespace('teams') IS NULL")" = t
psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/05-teams.sql
psql -X -v ON_ERROR_STOP=1 -d ridge -c "INSERT INTO teams.directory(request_id,name,city,intro) VALUES(gen_random_uuid(),'保留车队','测试','')"
if psql -X -v ON_ERROR_STOP=1 -d ridge -f deploy/05-teams-rollback-empty.sql >"$base/guard.log" 2>&1; then
    echo 'Unsafe team rollback' >&2
    exit 1
fi
grep -q 'teams data exists' "$base/guard.log"
test "$(psql -XAt -d ridge -c 'SELECT count(*) FROM teams.directory')" = 1
echo 'Team rollback guard passed'
