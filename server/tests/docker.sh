#!/usr/bin/env bash
# Exercise a disposable cluster without access to the host network or a host DB.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
mkdir "$tmp/socket"
# Parent directory is 0700. The socket directory is shared only with this container.
chmod 777 "$tmp/socket"
cid=""
cleanup(){
  if [[ -n "$cid" ]]; then docker stop -t 3 "$cid" >/dev/null; fi
  rmdir "$tmp/socket" "$tmp" 2>/dev/null || true
}
trap cleanup EXIT
cid=$(docker run --rm --detach --pull=never --network none --tmpfs /var/lib/postgresql/data:rw,size=480m \
  -v "$tmp/socket:/var/run/postgresql" -v "$PWD:/src:ro" -w /src \
  -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_INITDB_ARGS="--locale=C --encoding=UTF8" \
  "${RIDGE_PG_IMAGE:-postgres:17-alpine}" -c listen_addresses='' -c unix_socket_permissions=0777)
psql(){ docker exec -i "$cid" psql -X -v ON_ERROR_STOP=1 -U postgres "$@"; }
for ((i=0;i<100;i++)); do
  if docker exec "$cid" sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -q -U postgres'; then break; fi
  sleep 0.25
done
psql -f deploy/01-bootstrap.sql
for migration in deploy/[0-9][0-9]-*.sql; do
  [[ "$migration" == *rollback* || "$migration" == *bootstrap* ]] && continue
  psql -d ridge -f "$migration"
done
for db in ridge_local ridge_safety ridge_dashboard ridge_control ridge_park ridge_android; do
  psql -c "CREATE DATABASE $db TEMPLATE ridge"
done
psql -d ridge_local -f tests/fixture.sql
export PGHOST="$tmp/socket" PGPORT=5432 PGUSER=postgres
export RIDGE_TEST_DSN="host=$PGHOST port=$PGPORT dbname=ridge_local user=$PGUSER sslmode=disable options='-c role=ridge_api'"
export RIDGE_AUTH_TEST_DSN="host=$PGHOST port=$PGPORT dbname=ridge_local user=$PGUSER sslmode=disable options='-c role=ridge_auth'"
export RIDGE_ANDROID_TEST_DSN="${RIDGE_AUTH_TEST_DSN/ridge_local/ridge_android}"
export RIDGE_USER_TEST_DSN="host=$PGHOST port=$PGPORT dbname=ridge_local user=$PGUSER sslmode=disable"
export RIDGE_SAFETY_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_safety}"
export RIDGE_CONTROL_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_control}"
export RIDGE_DASH_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_dashboard}"
export RIDGE_PARK_TEST_DSN="${RIDGE_USER_TEST_DSN/ridge_local/ridge_park}"
export RIDGE_CONSOLE_TEST_DSN="$RIDGE_DASH_TEST_DSN options='-c role=ridge_console'"
go test -mod=readonly -count=1 -v "$@" ./...
