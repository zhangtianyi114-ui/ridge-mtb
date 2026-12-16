#!/usr/bin/env bash
# Fresh, dedicated cluster only. Invoke as root in the unpacked lab bundle.
set -euo pipefail
cd "$(dirname "$0")/.."
test "$(id -u)" = 0
pg=/usr/lib/postgresql/16/bin
dir=/var/lib/ridge-labpg
test -x "$pg/initdb" && test -x ./ridge-lab
for path in "$dir" /run/ridge-lab-db /run/ridge-lab.sock /opt/ridge-lab /etc/ridge-lab /etc/systemd/system/ridge-lab{,-db}.service /etc/systemd/system/ridge-lab.socket; do
    if [[ -e "$path" || -L "$path" ]]; then echo "Lab path already in use: $path"; exit 1; fi
done
for user in ridgelabdb ridgelabauth; do
    if getent passwd "$user" >/dev/null || getent group "$user" >/dev/null; then exit 1; fi
done
test -s invites && test -s install.sha
getent group caddy >/dev/null
for user in ridgelabdb ridgelabauth; do
    useradd --system --no-create-home --user-group --shell /usr/sbin/nologin "$user"
done
install -d -m 0755 /opt/ridge-lab /opt/ridge-lab/{deploy,migrations}
install -m 0644 deploy/*.sql /opt/ridge-lab/deploy/
install -m 0644 migrations/*.sql /opt/ridge-lab/migrations/
install -m 0750 -g ridgelabauth ridge-lab /opt/ridge-lab/
install -d -m 0700 /etc/ridge-lab
install -m 0600 invites /etc/ridge-lab/invites
install -m 0600 install.sha /etc/ridge-lab/download
(umask 077; openssl rand -hex 32 >/etc/ridge-lab/lab-key)
install -m 0644 lab/ridge-lab.{service,socket} lab/ridge-lab-db.service /etc/systemd/system/
install -d -m 0700 -o ridgelabdb -g ridgelabdb "$dir"
cd /opt/ridge-lab
runuser -u ridgelabdb -- "$pg/initdb" -D "$dir" --locale=C --encoding=UTF8 --auth-local=peer --auth-host=reject >/dev/null
cat >>"$dir/postgresql.conf" <<'PG'
cluster_name = 'ridge_lab'
listen_addresses = ''
port = 55432
unix_socket_directories = '/run/ridge-lab-db'
unix_socket_permissions = 0770
shared_buffers = 24MB
max_connections = 12
maintenance_work_mem = 16MB
work_mem = 1MB
max_wal_size = 128MB
min_wal_size = 32MB
max_worker_processes = 2
max_parallel_workers = 0
autovacuum_max_workers = 1
jit = off
log_min_error_statement = panic
log_parameter_max_length_on_error = 0
PG
cat >"$dir/pg_hba.conf" <<'PG'
local all ridgelabdb peer
local ridge ridge_auth peer map=ridgelab
local all all reject
PG
echo 'ridgelab ridgelabauth ridge_auth' >"$dir/pg_ident.conf"
systemctl daemon-reload
systemctl enable --now ridge-lab-db.service
psql_lab(){
    runuser -u ridgelabdb -- env -i PATH=/usr/bin:/bin "$pg/psql" -X -w -v ON_ERROR_STOP=1 -q -U ridgelabdb -h /run/ridge-lab-db -p 55432 "$@"
}
test "$(psql_lab -d postgres -Atc "SELECT current_setting('data_directory')='$dir' AND current_setting('cluster_name')='ridge_lab' AND current_user='ridgelabdb' AND inet_server_addr() IS NULL AND NOT EXISTS(SELECT FROM pg_database WHERE datname='ridge')")" = t
psql_lab -d postgres -f deploy/01-bootstrap.sql
for migration in deploy/[0-9][0-9]-*.sql; do
    [[ "$migration" == *rollback* || "$migration" == *bootstrap* ]] && continue
    psql_lab -d ridge -f "$migration"
done
psql_lab -d ridge <<'SQL'
INSERT INTO ops.releases(channel,notice,publishing,team_creation,cloud_backup,weather,code,name,minimum,url,notes)
VALUES ('preview','',false,false,true,false,21,'0.11.1',0,'','');
SELECT current_setting('cluster_name'), current_setting('listen_addresses')='', count(*) FROM auth.accounts;
SQL
systemctl enable --now ridge-lab.socket
systemctl start ridge-lab.service
curl --retry 2 -fsS --max-time 5 --unix-socket /run/ridge-lab.sock http://localhost/readyz
