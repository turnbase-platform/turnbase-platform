#!/usr/bin/env bash
# Checks the templates without an account: formatting, types, and the tests against a mocked provider (IMP-M22-13).
# Needs tofu, and the network once for the provider. Run from anywhere: deploy/tofu/test/check.sh
set -euo pipefail
cd "$(dirname "$0")/.."

tofu fmt -check -recursive -diff

# In a copy, with only the files git knows of or would add: no real terraform.tfvars or state is read, and what the tests leave behind goes with it.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
git ls-files -z --cached --others --exclude-standard | xargs -0 cp --parents -t "$work"
cd "$work"
# No credentials: if a test ever stops using the mock, it fails instead of reaching the account.
unset "${!OVH_@}"
export HOME="$work" TF_VAR_state_passphrase=not-a-real-passphrase

tofu init -backend=false -input=false -lockfile=readonly -no-color >init.log || { cat init.log; exit 1; }
tofu validate -no-color
tofu test -no-color 2>&1 | tee test.log

# The tests end by destroying what they made in the mock. The two resources that hold data must refuse.
for resource in ovh_vps.server ovh_cloud_storage_object_bucket.backup; do
  if ! tr '\n' ' ' <test.log | grep -Eq "Resource instance $resource has +prevent_destroy +set"; then
    echo "FAIL: $resource can be destroyed" >&2
    exit 1
  fi
done
echo "OK. The 'cannot be destroyed' errors above are expected: they are the guard working."
