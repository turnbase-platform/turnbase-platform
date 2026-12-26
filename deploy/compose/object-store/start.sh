#!/bin/sh
# Writes who may do what in the object store, then starts it (ADR-0028). Each service has a key of its own, and the
# list is read only here, so a new key needs a restart. Used by docker-compose.yml and by the chart, which has a copy.
set -eu

refuse() { echo "object-store: $1" >&2; exit 1; }

# The list is JSON. A value that would end its string early could change the rights of another key.
for name in OBJECT_STORE_ADMIN_ACCESS_KEY OBJECT_STORE_ADMIN_SECRET_KEY \
  TURNBASE_ARTIFACT_STORE_ACCESS_KEY TURNBASE_ARTIFACT_STORE_SECRET_KEY \
  TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY TURNBASE_GAMEHOST_ARTIFACT_STORE_SECRET_KEY; do
  eval "value=\${$name:-}"
  [ -n "$value" ] || refuse "$name is empty"
  case $value in
    *[\"\\]* | *[[:cntrl:]]*) refuse "$name contains a quote, a backslash or a control character" ;;
  esac
done
[ "$TURNBASE_ARTIFACT_STORE_ACCESS_KEY" != "$OBJECT_STORE_ADMIN_ACCESS_KEY" ] ||
  refuse 'TURNBASE_ARTIFACT_STORE_ACCESS_KEY is the same key as OBJECT_STORE_ADMIN_ACCESS_KEY'
for other in "$OBJECT_STORE_ADMIN_ACCESS_KEY" "$TURNBASE_ARTIFACT_STORE_ACCESS_KEY"; do
  [ "$TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY" != "$other" ] ||
    refuse 'TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY is the same key as that of another service'
done

bucket=${TURNBASE_ARTIFACT_STORE_BUCKET:?}
keys=/run/object-store/identities.json
rm -f "$keys"
umask 077
cat > "$keys" <<JSON
{"identities": [
  {"name": "admin",
   "credentials": [{"accessKey": "$OBJECT_STORE_ADMIN_ACCESS_KEY", "secretKey": "$OBJECT_STORE_ADMIN_SECRET_KEY"}],
   "actions": ["Admin", "Read", "Write", "List", "Tagging"]},
  {"name": "platform",
   "credentials": [{"accessKey": "$TURNBASE_ARTIFACT_STORE_ACCESS_KEY", "secretKey": "$TURNBASE_ARTIFACT_STORE_SECRET_KEY"}],
   "actions": ["Read:$bucket", "Write:$bucket", "List:$bucket"]},
  {"name": "gamehost",
   "credentials": [{"accessKey": "$TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY", "secretKey": "$TURNBASE_GAMEHOST_ARTIFACT_STORE_SECRET_KEY"}],
   "actions": ["Read:$bucket/artifacts/*"]}
]}
JSON
chmod 0400 "$keys"
chown seaweed "$keys"
umask 022

# The parts of the store talk to each other without a password, so all but the S3 port listen on 127.0.0.1 only.
# Uploads stop at minFreeSpace, while the database on the same disk still has room.
exec /entrypoint.sh server \
  -s3 -s3.config="$keys" \
  -ip=127.0.0.1 -ip.bind=127.0.0.1 -s3.ip.bind=0.0.0.0 \
  -s3.port.iceberg=0 -s3.port.lance=0 \
  -master.telemetry=false \
  -volume.max=20 -volume.minFreeSpace="${OBJECT_STORE_MIN_FREE:-2GiB}"
