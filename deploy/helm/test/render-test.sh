#!/usr/bin/env bash
# Renders the chart the way each kind of environment installs it and checks what comes out (IMP-M22-12).
# Needs helm; no cluster. Run from anywhere: deploy/helm/test/render-test.sh
set -uo pipefail
cd "$(dirname "$0")"
CHART=../turnbase
LOCAL=(-f "$CHART/values-local.yaml" -f values-secrets.yaml)
HOSTED=(-f "$CHART/values-hosted.example.yaml")
HTTPS=(--set origins.platform=https://a.example --set 'origins.gameFrontendTemplate=https://{gameId}.b.example')
failures=0
fail() { echo "FAIL: $*" >&2; failures=$((failures + 1)); }

render() { helm template tb "$CHART" -n test "$@"; }

# expect NAME RENDERED REGEX...: every regex matches a line. `!REGEX`: none does.
expect() {
  local name=$1 rendered=$2 pattern
  shift 2
  for pattern in "$@"; do
    if [[ $pattern == !* ]]; then
      grep -Eq -- "${pattern#!}" <<<"$rendered" && fail "$name: unexpected /${pattern#!}/"
    else
      grep -Eq -- "$pattern" <<<"$rendered" || fail "$name: missing /$pattern/"
    fi
  done
}

# refuse NAME MESSAGE ARGS...: rendering fails, and says why.
refuse() {
  local name=$1 message=$2 output
  shift 2
  if output=$(render "$@" 2>&1); then
    fail "$name: rendered"
  else
    grep -Fq -- "$message" <<<"$output" || fail "$name: failed with something else: $output"
  fi
}

out=$(render "${LOCAL[@]}") || fail "local does not render"
expect local "$out" \
  'SPRING_PROFILES_ACTIVE: "local"' 'jdbc:postgresql://tb-postgres:5432/turnbase"' \
  'SPRING_DATA_REDIS_HOST: "tb-redis"' 'http://tb-minio:9000"' 'name: tb-minio-init-1' \
  '!SPRING_PROFILES_ACTIVE: "production"' '!^  tls:' '!SPRING_DATA_REDIS_SSL_ENABLED'
[ "$(grep -c '^kind: StatefulSet' <<<"$out")" = 3 ] || fail "local: expected three StatefulSets"
# The rules reach Prometheus whole, it looks at every pod, and it can tell the Alertmanager.
expect "alerts" "$out" 'alert: GameMadeForbiddenCall' 'alert: SandboxesNotWatched' "names: \\['tb-gamehost-pods'\\]" \
  "names: \\['tb-platform-pods'\\]" "targets: \\['tb-alertmanager:9093'\\]" '/etc/prometheus/alert-rules.yml' '!webhook_configs' \
  'source_matchers: .*PostgresDown.RedisDown'

# PostgreSQL and Redis are watched, by a role made for it, and Grafana has the dashboards Compose has.
expect "alert timing" "$out" "evaluation_interval: 15s"
expect "exporters" "$out" "targets: \\['tb-postgres-exporter:9187'\\]" "targets: \\['tb-redis-exporter:9121'\\]" \
  'CREATE ROLE turnbase_monitor' 'value: turnbase_monitor' 'shared_preload_libraries=pg_stat_statements' \
  'pg_stat_statements.track_utility=off' 'REDIS_EXPORTER_CONNECTION_TIMEOUT'
for dashboard in "$CHART"/files/dashboards/*.json; do
  grep -Fq "  $(basename "$dashboard"): |" <<<"$out" || fail "dashboards: $(basename "$dashboard") is missing"
done
expect "dashboards" "$out" '^  dashboards.yaml: \|' '"trace_id":'

out=$(render "${LOCAL[@]}" --set observability.enabled=false) || fail "no observability does not render"
expect "no observability" "$out" '!exporter' '!pg_stat_statements' '!grafana'

out=$(render "${LOCAL[@]}" --set observability.alertmanager.webhookUrl=https://hook.example/x) || fail "a webhook does not render"
expect "alerts with a webhook" "$out" 'url: "https://hook.example/x"' 'secretName: tb-alertmanager'

# nginx looks the platform up itself and knows no search domains, so a short name would never resolve.
expect "the frontend's upstream is a full name" "$out" \
  'TURNBASE_FRONTEND_UPSTREAM: "tb-platform\.[a-z0-9-]+\.svc\.cluster\.local:8080"'

out=$(render -f values-secrets.yaml "${HTTPS[@]}") || fail "the defaults do not render"
expect "a chart nobody configured" "$out" 'SPRING_PROFILES_ACTIVE: "production"' '!SPRING_PROFILES_ACTIVE: "local"'

# No secret value is given here, so rendering at all proves that none is needed.
out=$(render "${HOSTED[@]}") || fail "hosted does not render"
expect hosted "$out" \
  'SPRING_PROFILES_ACTIVE: "production"' \
  'jdbc:postgresql://postgres.example.internal:5432/turnbase\?sslmode=require"' \
  'SPRING_DATA_REDIS_HOST: "redis.example.internal"' 'SPRING_DATA_REDIS_SSL_ENABLED: "true"' \
  'SPRING_DATA_REDIS_USERNAME: "turnbase"' \
  'TURNBASE_ARTIFACT_STORE_ENDPOINT: "https://s3.example-region.example.com"' \
  'TURNBASE_ARTIFACT_STORE_REGION: "example-region"' \
  'name: "?turnbase-platform-secrets' 'name: "?turnbase-gamehost-secrets' 'name: "?turnbase-grafana-secrets' \
  '^  tls:' 'secretName: turnbase-games-tls' \
  '!^kind: Secret' '!^kind: StatefulSet' '!tb-(postgres|redis|minio)($|[^-]|-[^e])' \
  'name: "?turnbase-monitoring-secrets' 'postgres.example.internal:5432/turnbase\?sslmode=require"' \
  'rediss://redis.example.internal:6379' '!name: tb-monitor-role' '!SPRING_PROFILES_ACTIVE: "local"'
[ "$(grep -c 'TRUSTED_PROXIES: "10.0.0.0/8,172.16.0.0/12"' <<<"$out")" = 2 ] ||
  fail "hosted: the frontend and the platform must trust the same proxies"

out=$(render "${LOCAL[@]}" --set postgres.existingSecret=my-pg --set redis.existingSecret=my-redis \
  --set minio.existingSecret=my-minio --set platform.existingSecret=my-platform) ||
  fail "existing secrets for the bundled databases do not render"
expect "existing secrets, bundled databases" "$out" 'name: "?my-pg' 'name: "?my-redis' 'name: "?my-minio' 'name: "?my-platform'
[ "$(grep -c '^kind: Secret' <<<"$out")" = 3 ] || fail "only the gamehost, grafana and exporter Secrets should be left"

out=$(render "${LOCAL[@]}" --set-string 'ingress.annotations.nginx\.ingress\.kubernetes\.io/proxy-read-timeout=99' \
  --set-string 'ingress.annotations.cert-manager\.io/cluster-issuer=le') || fail "ingress annotations do not render"
expect "ingress annotations" "$out" 'proxy-read-timeout: "?99' 'cluster-issuer: "?le' '!proxy-read-timeout: "?3600'

refuse "production over http" "origins.platform must be https" -f values-secrets.yaml
refuse "games over http" "origins.gameFrontendTemplate must be https" -f values-secrets.yaml \
  --set origins.platform=https://a.example
refuse "external postgres without a host" "postgres.external.host" "${LOCAL[@]}" --set postgres.enabled=false
refuse "external redis without a host" "redis.external.host" "${LOCAL[@]}" --set redis.enabled=false
refuse "external store without an endpoint" "minio.external.endpoint" "${LOCAL[@]}" --set minio.enabled=false
refuse "no password" "must be set" -f "$CHART/values-local.yaml"

helm lint "$CHART" "${LOCAL[@]}" --quiet || fail "helm lint, local"
helm lint "$CHART" "${HOSTED[@]}" --quiet || fail "helm lint, hosted"

[ "$failures" = 0 ] || { echo "$failures check(s) failed" >&2; exit 1; }
echo "chart OK"
