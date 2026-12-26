{{/*
Common labels, applied to every resource this chart creates.
*/}}
{{- define "turnbase.labels" -}}
app.kubernetes.io/part-of: turnbase
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version | replace "+" "_" }}
{{- end }}

{{/*
Selector labels for a named component (platform, gamehost, postgres, redis, object-store, ...).
*/}}
{{- define "turnbase.selectorLabels" -}}
app.kubernetes.io/name: {{ .component }}
app.kubernetes.io/instance: {{ .root.Release.Name }}
{{- end }}

{{/*
The Secret a component reads: `existingSecret` from its values, or the one this chart creates.
*/}}
{{- define "turnbase.secretName" -}}
{{ .values.existingSecret | default (printf "%s-%s" .root.Release.Name .component) }}
{{- end }}

{{/*
An origin from `origins`, refused when it is http outside the `local` profile or behind ingress.tls: the
session cookie is marked Secure from the origin's scheme (hosted-environment.md).
*/}}
{{- define "turnbase.origin" -}}
{{- $origin := index .root.Values.origins .name -}}
{{- if and (or (ne .root.Values.springProfile "local") .root.Values.ingress.tls) (not (hasPrefix "https://" $origin)) -}}
{{- fail (printf "origins.%s must be https outside springProfile=local, and wherever ingress.tls is set; it is %s" .name $origin) -}}
{{- end -}}
{{ $origin }}
{{- end }}

{{/*
Where the platform and the Game Host find Redis and the artifact store: the chart's own, or `external`.
Shared by their two ConfigMaps.
*/}}
{{- define "turnbase.sharedStoresEnv" -}}
{{- if .Values.redis.enabled }}
SPRING_DATA_REDIS_HOST: "{{ .Release.Name }}-redis"
SPRING_DATA_REDIS_PORT: "6379"
{{- else }}
{{- with .Values.redis.external }}
SPRING_DATA_REDIS_HOST: {{ required "redis.external.host must be set when redis.enabled is false" .host | quote }}
SPRING_DATA_REDIS_PORT: {{ .port | quote }}
SPRING_DATA_REDIS_SSL_ENABLED: {{ .tls | quote }}
{{- if .username }}
SPRING_DATA_REDIS_USERNAME: {{ .username | quote }}
{{- end }}
{{- end }}
{{- end }}
{{- if .Values.objectStore.enabled }}
TURNBASE_ARTIFACT_STORE_ENDPOINT: "http://{{ .Release.Name }}-object-store:8333"
{{- else }}
{{- with .Values.objectStore.external }}
TURNBASE_ARTIFACT_STORE_ENDPOINT: {{ required "objectStore.external.endpoint must be set when objectStore.enabled is false" .endpoint | quote }}
TURNBASE_ARTIFACT_STORE_REGION: {{ .region | quote }}
{{- end }}
{{- end }}
TURNBASE_ARTIFACT_STORE_BUCKET: {{ .Values.objectStore.bucket | quote }}
{{- end }}
