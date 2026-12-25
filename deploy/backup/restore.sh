#!/usr/bin/env bash
# Puts a lost or damaged platform back from its backup: the game files, the database, the deletions made since, and
# then the services. When to use what: ../runbooks/Restore.md.
#
#   restore.sh --private-key FILE [--at UTC-TIME] [--timeline N] [--database ID] [--replace] [--yes] [service ...]
#
#   --at        go back to this moment instead of the last change that was saved, e.g. 2026-12-31T23:59:00Z
#   --timeline  follow this history instead of the newest one. For a second try after a wrong --at
#   --database  needed when the store holds the backups of more than one database
#   --replace   the volume holds a database: put this one in its place, and keep a copy of the old one
#   --yes       do not ask
#   service     what to start at the end. Default: everything
#
# Like any docker compose command it follows COMPOSE_FILE and COMPOSE_PROJECT_NAME. The default is this
# repository's local stack with the stand-in store.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)

fail() { echo "restore: $*" >&2; exit 1; }

key='' yes='' at='' replace='' options=() services=()
while [ $# -gt 0 ]; do
  case $1 in
    --private-key) key=${2:?}; shift 2 ;;
    --at) at=${2:?}; options+=("$1" "$2"); shift 2 ;;
    --timeline | --database) options+=("$1" "${2:?}"); shift 2 ;;
    --replace) options+=("$1"); replace=yes; shift ;;
    --yes) yes=yes; shift ;;
    -*) sed -n '2,/^set /p' "$0" | sed '$d; s/^# \{0,1\}//' >&2; exit 2 ;;
    *) services+=("$1"); shift ;;
  esac
done
[ -r "$key" ] || fail 'the private key is needed: --private-key FILE'

if [ -z "${COMPOSE_FILE:-}" ]; then
  compose=$here/../compose
  export COMPOSE_FILE=$compose/docker-compose.yml:$compose/docker-compose.backup.yml:$compose/docker-compose.backup-store.yml
fi
project=$(docker compose config --format json | sed -n 's/^  "name": "\(.*\)",$/\1/p')
[ -n "$project" ] || fail 'docker compose does not say which project this is'

echo "restore: project $project, to ${at:-the last change that was saved}. Everybody has to log in again, and games in progress start over."
if [ -z "$yes" ]; then
  read -r -p 'Type "restore" to go on: ' answer
  [ "$answer" = restore ] || fail 'nothing was changed'
fi
started=$SECONDS
time=$(date -u +%Y%m%dT%H%M%SZ)
log=$here/../../target/restore-$time
mkdir -p "$log"

docker compose stop frontend gamehost platform backup postgres

run=(docker compose run --rm -T)
if [ -n "$replace" ]; then
  previous=${project}_postgres-before-$time
  "${run[@]}" -v "$previous:/previous" restore "${options[@]}" < "$key"
  echo "restore: the old database is in the volume $previous. Remove it when you no longer need it."
else
  "${run[@]}" restore ${options[@]+"${options[@]}"} < "$key"
fi

# Whoever deleted their account after the moment of the backup must not come back with it. The same start of the
# platform ends every session: one that was logged out since then would be open again.
"${run[@]}" restore --deleted-accounts < /dev/null > "$log/deleted-accounts"
echo "restore: repeating $(wc -l < "$log/deleted-accounts") account deletions"
"${run[@]}" -v "$(cd "$log" && pwd):/restore:ro" platform --turnbase.restore.deleted-accounts-file=/restore/deleted-accounts \
  < /dev/null > "$log/platform.log" 2>&1 ||
  { tail -20 "$log/platform.log" >&2; fail 'the deletions were not repeated, so nothing was started'; }

# Redis remembers rooms, sessions and leases of the time that was lost.
docker compose up -d --wait redis
docker compose exec -T redis sh -c 'REDISCLI_AUTH="$TURNBASE_REDIS_PASSWORD" redis-cli FLUSHALL' > /dev/null

docker compose up -d --wait ${services[@]+"${services[@]}"}
echo "restore: done in $((SECONDS - started)) s. The log is in target/restore-$time"
