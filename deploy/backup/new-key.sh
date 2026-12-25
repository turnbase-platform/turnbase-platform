#!/usr/bin/env bash
# Makes the key pair for the backups: new-key.sh [directory]. The server gets the public half, which can only
# encrypt. The private half is what a restore needs: move it to a password manager, off this machine.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
dir=${1:-$here/../../.secrets/backup}
if [ -e "$dir/public.asc" ]; then
  echo "$dir/public.asc exists. A new key cannot read the old backups, so it is not replaced." >&2
  exit 1
fi
docker build -q --target keygen -t turnbase/backup-keygen:dev "$here" > /dev/null
umask 077
mkdir -p "$dir"
keys=$(docker run --rm --network none turnbase/backup-keygen:dev)
awk '/BEGIN PGP PRIVATE/ { exit } { print }' <<< "$keys" > "$dir/public.asc"
awk '/BEGIN PGP PRIVATE/ { on = 1 } on { print }' <<< "$keys" > "$dir/private.asc"
grep -q 'END PGP PUBLIC' "$dir/public.asc" && grep -q 'END PGP PRIVATE' "$dir/private.asc"
chmod 644 "$dir/public.asc" # read by the database's own user inside its container
chmod 711 "$dir"
echo "public key:  $dir/public.asc"
echo "private key: $dir/private.asc  <- move it to a password manager; without it no backup can be restored"
