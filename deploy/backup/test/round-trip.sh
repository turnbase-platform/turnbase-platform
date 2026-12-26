#!/usr/bin/env bash
# Backs up a platform, undoes a mistake on it, loses it, and builds it again on a "server" that has nothing but the
# private key and the backup store. Everything is made for this test and removed at the end; no port is opened, so
# another stack may run beside it. Takes about four minutes.
#
#   round-trip.sh      needs the images turnbase/platform:dev (docker build -t turnbase/platform:dev .)
#   KEEP=1             leaves the containers for a look
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
backup=$here/..
compose=$here/../../compose
name=turnbase-round-trip-$$
work=$here/../../../target/$name
mkdir -p "$work/no-seed-bundles"
work=$(cd "$work" && pwd)

why=''
fail() { why=$*; exit 1; }
step() { echo "--- $* ($SECONDS s)"; }
same() { [ "$2" = "$3" ] || fail "$1: expected '$2', got '$3'"; echo "ok: $1"; }

secrets() {
  cat <<ENV
TURNBASE_DB_OWNER_PASSWORD=owner-$1
TURNBASE_DB_APP_PASSWORD=app-$1
TURNBASE_REDIS_PASSWORD=redis-$1
OBJECT_STORE_ADMIN_ACCESS_KEY=store-admin-$1
OBJECT_STORE_ADMIN_SECRET_KEY=store-admin-password-$1
TURNBASE_ARTIFACT_STORE_ACCESS_KEY=games-$1
TURNBASE_ARTIFACT_STORE_SECRET_KEY=games-password-$1
TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY=gamehost-$1
TURNBASE_GAMEHOST_ARTIFACT_STORE_SECRET_KEY=gamehost-password-$1
TURNBASE_ADMIN_USERNAME=admin
TURNBASE_ADMIN_PASSWORD=admin-$1
TURNBASE_SEED_BUNDLES_HOST_DIR=$work/no-seed-bundles
TURNBASE_BACKUP_PUBLIC_KEY_FILE=$work/key/public.asc
TURNBASE_BACKUP_S3_ENDPOINT=http://backup-store:9000
TURNBASE_BACKUP_S3_REGION=us-east-1
TURNBASE_BACKUP_BUCKET=turnbase-backups
TURNBASE_BACKUP_S3_ACCESS_KEY=backup-writer
TURNBASE_BACKUP_S3_SECRET_KEY=backup-writer-password
TURNBASE_BACKUP_STORE_ROOT_USER=backup-root
TURNBASE_BACKUP_STORE_ROOT_PASSWORD=backup-root-password
ENV
}
secrets old > "$work/old.env"
secrets new > "$work/new.env"

# The store is the only thing that both servers can reach.
cat > "$work/server.yml" <<YML
services:
  postgres: { ports: !reset [], networks: [default, store] }
  redis: { ports: !reset [] }
  object-store: { ports: !reset [] }
  platform: { ports: !reset [], environment: { OTEL_SDK_DISABLED: "true" } }
  backup: { networks: [default, store], environment: { BACKUP_PASS_SECONDS: 5 } }
  restore: { networks: [default, store] }
networks:
  store: { name: $name-store, external: true }
YML
cat > "$work/store.yml" <<YML
services:
  backup-store: { networks: [default, store] }
YML
on() {
  server=$1
  export COMPOSE_PROJECT_NAME=$name-$1 COMPOSE_ENV_FILES=$work/$1.env
  COMPOSE_FILE=$compose/docker-compose.yml:$compose/docker-compose.backup.yml:$work/server.yml
  [ "$1" = new ] || COMPOSE_FILE+=:$compose/docker-compose.backup-store.yml:$work/store.yml
  export COMPOSE_FILE
}

cleanup() {
  result=$?
  if [ $result -ne 0 ]; then
    echo "--- the last lines of $server" >&2
    docker compose logs --no-color --tail 25 postgres backup platform >&2 || true
    echo "FAILED after $SECONDS s: ${why:-see above}" >&2
  fi
  if [ -z "${KEEP:-}" ]; then
    on new && docker compose down -v > /dev/null 2>&1 || true
    on old && docker compose down -v > /dev/null 2>&1 || true
    docker network rm "$name-store" > /dev/null 2>&1 || true
  fi
  exit $result
}
trap cleanup EXIT

sql() { docker compose exec -T postgres psql -XAtq -v ON_ERROR_STOP=1 -U turnbase_owner -d turnbase -c "$1"; }
stores() { docker compose exec -T backup bash -c ". backup-env; connect_mc; $1"; }
metric() { docker compose exec -T backup sed -n "s/^turnbase_backup_$1 //p" /run/metrics/metrics.txt; }
until_true() {
  local what=$1 end=$((SECONDS + 90))
  shift
  until "$@" 2> /dev/null; do
    [ $SECONDS -lt $end ] || fail "waited 90 s: $what"
    sleep 1
  done
}
copied() { [ "$(metric 'last_success_timestamp_seconds{part="database"}')" -gt 0 ]; }
chain_whole() { [ "$(metric chain_ok)" = 1 ]; }
file_saved() { stores 'mc stat backup/$BACKUP_BUCKET/game-files/round-trip/1.0.0.zip' > /dev/null; }
deletion_saved() { stores "mc stat backup/\$BACKUP_BUCKET/deleted-accounts/$1" > /dev/null; }
archived() { [ "$(sql "select last_archived_wal >= '$1' from pg_stat_archiver")" = t ]; }
hand_over() {
  local file
  file=$(sql 'select pg_walfile_name(pg_switch_wal())')
  until_true 'the last WAL file is archived' archived "$file"
}
user() {
  sql "insert into app_user (user_id, kind, username, username_skeleton, email, email_source)
       values ('$1', 'REGISTERED', '$2', '$2', '$2@example.com', 'SELF')"
}
# Without the accounts that the platform seeds.
names() { sql "select string_agg(username, ' ' order by username) from app_user where email is not null and user_id::text like '00000000-0000-4000-%'"; }
game() {
  sql "insert into game (game_id, title, short_description, badge) values ('$1', '$2', 'round trip', 'OFFICIAL')"
  sql "insert into game_version (version_id, game_id, version, status, declared_size_bytes, upload_expires_at, bundle_object_key)
       values ('$1', '$1', '1.0.0', 'ACTIVE', 1, now(), '$2/1.0.0.zip')"
}
kept=00000000-0000-4000-8000-000000000001 leaver=00000000-0000-4000-8000-000000000002

step 'a server with backups'
"$backup/new-key.sh" "$work/key" > /dev/null
"$backup/new-key.sh" "$work/other-key" > /dev/null
docker network create "$name-store" > /dev/null
on old
docker compose build -q postgres
docker compose up -d --no-build --wait postgres redis object-store platform backup 2> "$work/up.log" || { cat "$work/up.log" >&2; fail 'the server does not start'; }
user $kept kept
sql "insert into user_session (session_id, user_id, expires_at, key_id) values ('$kept', '$kept', now() + interval '1 day', 'k')"
game $kept round-trip
stores 'echo the-game | mc pipe --quiet games/$GAMES_BUCKET/round-trip/1.0.0.zip' > /dev/null
until_true 'a full copy of the database' copied
until_true 'the chain of WAL files is whole' chain_whole
echo 'ok: the first full copy is made without being asked for'

step 'the server cannot delete or read its backups'
! stores 'mc rm --recursive --force --versions backup/$BACKUP_BUCKET/postgres/' > /dev/null 2>&1 || fail 'the credential of the server can delete'
until_true 'a full copy after the attempt' copied
copy=$(stores 'mc find backup/$BACKUP_BUCKET/postgres --name "part_001.tar.*"' | head -1)
[ -n "$copy" ] || fail 'the full copy is gone'
! stores "mc cat $copy" | grep -aq PG_VERSION || fail 'the full copy is not encrypted'
echo 'ok: neither delete nor plain text'

step 'a mistake, and a deletion after it'
user $leaver leaver
user 00000000-0000-4000-8000-000000000003 after-the-copy
sleep 1
before=$(date -u +%FT%TZ)
sleep 2
sql "delete from app_user where username = 'after-the-copy'"
sql "update app_user set email = null, email_source = null, deleted_at = now(), deletion_reason = 'SELF_SERVICE' where user_id = '$leaver'"
docker compose exec -T redis sh -c 'REDISCLI_AUTH="$TURNBASE_REDIS_PASSWORD" redis-cli SET left-over 1' > /dev/null
until_true 'the deletion is saved' deletion_saved $leaver
until_true 'the game file is saved' file_saved
hand_over

if "$backup/restore.sh" --private-key "$work/key/private.asc" --yes platform > "$work/refused.log" 2>&1; then fail 'restored over a database without --replace'; fi
grep -q -- '--replace restores over it' "$work/refused.log" || { cat "$work/refused.log" >&2; fail 'the refusal does not say why'; }
echo 'ok: a volume with a database is not touched without --replace'

step "back to $before"
"$backup/restore.sh" --private-key "$work/key/private.asc" --at "$before" --replace --yes platform > "$work/mistake.log" 2>&1 ||
  { cat "$work/mistake.log" >&2; fail 'the restore to a moment'; }
grep '^restore:' "$work/mistake.log"
same 'the mistake is undone and the deleted account stays deleted' 'after-the-copy kept' "$(names)"
same 'every session is over' RESTORED "$(sql 'select distinct revoked_reason from user_session')"
same 'Redis is empty of the lost time' '' "$(docker compose exec -T redis sh -c 'REDISCLI_AUTH="$TURNBASE_REDIS_PASSWORD" redis-cli --raw GET left-over')"

# The sidecar is still off, so the only full copy lies before the branch: the next restore has to cross it.
step 'the server is lost'
user 00000000-0000-4000-8000-000000000004 second-history
game 00000000-0000-4000-8000-000000000004 never-copied
hand_over
docker compose stop postgres redis object-store platform > /dev/null 2>&1

step 'a new server, with other passwords'
on new
if "$backup/restore.sh" --private-key "$work/other-key/private.asc" --yes platform > "$work/wrong-key.log" 2>&1; then fail 'restored with the wrong key'; fi
grep -q 'Is this the right private key' "$work/wrong-key.log" || { cat "$work/wrong-key.log" >&2; fail 'the wrong key is not named as the reason'; }
echo 'ok: the wrong key is named as the reason'
"$backup/restore.sh" --private-key "$work/key/private.asc" --yes platform backup > "$work/lost.log" 2>&1 ||
  { cat "$work/lost.log" >&2; fail 'the restore on a new server'; }
grep '^restore:' "$work/lost.log"
same 'everything up to the last saved change is back' 'after-the-copy kept second-history' "$(names)"
same 'the game file is back' the-game "$(stores 'mc cat games/$GAMES_BUCKET/round-trip/1.0.0.zip')"
grep -q 'WARNING.*never-copied' "$work/lost.log" || fail 'the lost game file is not reported'
echo 'ok: a game whose file was never copied is reported'
until_true 'the new server makes its own full copy' copied
until_true 'its chain is whole' chain_whole
echo 'ok: the new server is backed up again'

# After a wrong --at, the changes that it dropped are still in the first history.
step 'back into the first history'
docker compose stop postgres backup platform > /dev/null 2>&1
docker compose run --rm -T -v /previous restore --timeline 1 --replace < "$work/key/private.asc" > "$work/first-history.log" 2>&1 ||
  { cat "$work/first-history.log" >&2; fail 'the restore of the first history'; }
latest=$(sed -n 's/.*the last change that came back is of \([^ ]*\) \([^.]*\).*/\1T\2Z/p' "$work/first-history.log")
[[ $latest > $before ]] || fail "the first history ends at '$latest', not after $before"
echo 'ok: the changes that the first restore dropped can still be reached'

# What restore.sh kept of the old database is not part of the Compose project.
[ -n "${KEEP:-}" ] || docker volume rm "$(sed -n 's/.* is in the volume \([^ ]*\)\. Remove.*/\1/p' "$work/mistake.log")" > /dev/null
step 'passed'
