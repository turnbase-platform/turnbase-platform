#!/usr/bin/env bash
# Checks what the object store lets each service do, and what another container can reach of it (ADR-0028).
# Starts the store alone, as a Compose project of its own that is removed at the end; no port is opened, so any
# other stack may run beside it. Takes about a minute.
#
#   object-store/test.sh
#   KEEP=1                 leaves the containers for a look
set -uo pipefail
cd "$(dirname "$0")/.." || exit 1

mc=pgsty/mc:RELEASE.2026-09-16T00-00-00Z
grpcurl=fullstorydev/grpcurl:v1.9.3@sha256:085e183ca334eb4e81ca81ee12cbb2b2737505d1d77f5e33dabc5d066593d998
work=$(mktemp -d)
export COMPOSE_PROJECT_NAME=turnbase-object-store-$$ COMPOSE_ENV_FILES=$work/env
export COMPOSE_FILE=$PWD/docker-compose.yml:$work/closed.yml
network=${COMPOSE_PROJECT_NAME}_default

cat > "$work/env" <<ENV
TURNBASE_DB_OWNER_PASSWORD=x
TURNBASE_DB_APP_PASSWORD=x
TURNBASE_REDIS_PASSWORD=x
TURNBASE_ADMIN_USERNAME=x
TURNBASE_ADMIN_PASSWORD=x
OBJECT_STORE_ADMIN_ACCESS_KEY=check-admin
OBJECT_STORE_ADMIN_SECRET_KEY=check-admin-secret
TURNBASE_ARTIFACT_STORE_ACCESS_KEY=check-platform
TURNBASE_ARTIFACT_STORE_SECRET_KEY=check-platform-secret
TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY=check-gamehost
TURNBASE_GAMEHOST_ARTIFACT_STORE_SECRET_KEY=check-gamehost-secret
ENV
cat > "$work/closed.yml" <<YML
services:
  object-store: { ports: !reset [] }
YML
# The one call that would add a user while the store runs, cut down to the fields it needs.
cat > "$work/identity.proto" <<'PROTO'
syntax = "proto3";
package messaging_pb;
message Credential { string access_key = 1; string secret_key = 2; }
message Identity { string name = 1; repeated Credential credentials = 2; repeated string actions = 3; }
message PutIdentityRequest { Identity identity = 1; }
message PutIdentityResponse {}
service SeaweedS3IamCache { rpc PutIdentity (PutIdentityRequest) returns (PutIdentityResponse); }
PROTO
chmod -R a+rX "$work"

cleanup() {
  [ -n "${KEEP:-}" ] || docker compose down -v > /dev/null 2>&1
  rm -rf "$work"
}
trap cleanup EXIT

failed=0
pass() { echo "ok: $1"; }
fail() { echo "FAILED: $1" >&2; failed=1; }
allowed() { local what=$1; shift; if "$@" > "$work/out" 2>&1; then pass "$what"; else fail "$what: $(tail -n 1 "$work/out")"; fi; }
# Refused by the store, not by a wrong address or a missing file.
denied() {
  local what=$1
  shift
  if "$@" > "$work/out" 2>&1; then fail "$what: it was allowed"
  elif grep -qiE 'access denied|insufficient permissions|access key .*does not exist|InvalidAccessKeyId' "$work/out"; then pass "$what"
  else fail "$what: $(tail -n 1 "$work/out")"; fi
}
as() {
  local key=$1 secret=$2
  shift 2
  docker run --rm -i --network "$network" -e "MC_HOST_s=http://$key:$secret@object-store:8333" "$mc" --quiet "$@"
}
platform() { as check-platform check-platform-secret "$@"; }
gamehost() { as check-gamehost check-gamehost-secret "$@"; }
port_open() { docker run --rm --network "$network" --entrypoint nc "$image" -z -w 3 object-store "$1"; }

docker compose up -d --wait object-store > "$work/up.log" 2>&1 || { cat "$work/up.log" >&2; docker compose logs object-store >&2; exit 1; }
image=$(docker compose config --images object-store)
allowed 'the init step works' docker compose run --rm object-store-init
allowed 'the init step works a second time' docker compose run --rm object-store-init

for port in 8080 8888 9333 18080 18888 19333 8181 9101; do
  if port_open "$port"; then fail "port $port is open to other containers"; else pass "port $port is closed to other containers"; fi
done
allowed 'port 8333 is open' port_open 8333

denied 'a list without a key' docker run --rm --network "$network" -e MC_HOST_s=http://object-store:8333 "$mc" --quiet ls s/turnbase-bundles
denied 'a list with an unknown key' as intruder intruder-secret ls s/turnbase-bundles
docker run --rm --network "$network" -v "$work/identity.proto:/identity.proto:ro" "$grpcurl" -plaintext -max-time 5 \
  -import-path / -proto identity.proto \
  -d '{"identity":{"name":"intruder","credentials":[{"access_key":"intruder","secret_key":"intruder-secret"}],"actions":["Admin"]}}' \
  object-store:18333 messaging_pb.SeaweedS3IamCache/PutIdentity > "$work/identity.log" 2>&1
if grep -q Unauthenticated "$work/identity.log"; then pass 'nobody can add a user over the network'; else fail "adding a user: $(cat "$work/identity.log")"; fi

for key in artifacts/x incoming/x published/x; do
  allowed "the platform writes $key" platform pipe "s/turnbase-bundles/$key" <<< hello
done
allowed 'the platform reads and lists' platform ls s/turnbase-bundles/incoming/
denied 'the platform cannot make a bucket' platform mb s/another
allowed 'the Game Host reads artifacts/x' gamehost cat s/turnbase-bundles/artifacts/x
denied 'the Game Host cannot read incoming/x' gamehost cat s/turnbase-bundles/incoming/x
denied 'the Game Host cannot read published/x' gamehost cat s/turnbase-bundles/published/x
denied 'the Game Host cannot list' gamehost ls s/turnbase-bundles/artifacts/
denied 'the Game Host cannot write artifacts/y' gamehost pipe s/turnbase-bundles/artifacts/y <<< no
gamehost rm s/turnbase-bundles/artifacts/x > /dev/null 2>&1
allowed 'the Game Host cannot delete artifacts/x' platform cat s/turnbase-bundles/artifacts/x

# What a browser asks before it uploads.
preflight() {
  printf 'OPTIONS /turnbase-bundles/incoming/x HTTP/1.1\r\nHost: object-store:8333\r\nOrigin: %s\r\nAccess-Control-Request-Method: PUT\r\nAccess-Control-Request-Headers: content-type,x-amz-checksum-sha256,if-none-match\r\nConnection: close\r\n\r\n' "$1" |
    docker run --rm -i --network "$network" --entrypoint nc "$image" -w 5 object-store 8333
}
answer=$(preflight http://turnbase.localhost:8080)
if grep -qi 'access-control-allow-origin: http://turnbase.localhost:8080' <<< "$answer"; then pass 'the platform page may upload'; else fail "the platform page may not upload: $answer"; fi
answer=$(preflight http://somewhere.else)
if grep -qi 'access-control-allow-origin' <<< "$answer"; then fail 'any page may upload'; else pass 'another page may not upload'; fi

# start.sh alone: what it does with a value that would break the list of keys.
refused() {
  local what=$1 variable=$2 value=$3 log
  if log=$(timeout 20 docker compose run --rm -T -e "$variable=$value" object-store 2>&1); then fail "$what: the store started"
  elif ! grep -q "$variable" <<< "$log"; then fail "$what: the message does not name $variable: $(tail -n 1 <<< "$log")"
  elif [ -n "$value" ] && grep -qF -- "$value" <<< "$log"; then fail "$what: the message shows the value"
  else pass "$what is refused, by name"; fi
}
refused 'a secret with a quote' TURNBASE_ARTIFACT_STORE_SECRET_KEY 'half"secret'
refused 'a secret with a backslash' TURNBASE_GAMEHOST_ARTIFACT_STORE_SECRET_KEY 'half\secret'
refused 'a secret with a line break' OBJECT_STORE_ADMIN_SECRET_KEY $'half\nsecret'
refused 'an empty secret' OBJECT_STORE_ADMIN_SECRET_KEY ''
refused 'one key for two services' TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY check-platform

[ $failed = 0 ] && echo 'object store: every check passed'
exit $failed
