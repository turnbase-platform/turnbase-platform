#!/usr/bin/env bash
# Every alert has a runbook page and links to it, and every page belongs to an alert, except the restore procedure. Run from anywhere.
set -uo pipefail
cd "$(dirname "$0")"
RULES=../helm/turnbase/files/alert-rules.yml
URL=https://github.com/turnbase-platform/turnbase-platform/blob/master/deploy/runbooks
failures=0
fail() { echo "FAIL: $*" >&2; failures=$((failures + 1)); }

# One line per rule: the alert, then its link.
rules=$(awk '
  /^ *- alert:/ { if (name) print name, url; name = $3; url = "-" }
  /^ *runbook_url:/ { url = $2 }
  END { if (name) print name, url }' "$RULES")
[ -n "$rules" ] || fail "no alert found in $RULES"

while read -r name url; do
  [ -f "$name.md" ] || fail "alert $name has no page"
  [ "$url" = "$URL/$name.md" ] || fail "alert $name links to $url"
  grep -Fq "[$name]($name.md)" README.md || fail "README.md does not list $name"
done <<<"$rules"

for page in *.md; do
  case $page in README.md | Restore*) continue ;; esac
  grep -q "^${page%.md} " <<<"$rules" || fail "page $page belongs to no alert"
done

[ "$failures" = 0 ] || { echo "$failures check(s) failed" >&2; exit 1; }
echo "runbooks OK"
