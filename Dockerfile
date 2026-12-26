# Platform Monolith — plain Java 21.
#
# Single-stage: the jar is built by `./mvnw verify`/`package` before `docker build` runs (CI
# runs both in the same job), not inside the image. Building here too would mean resolving
# every dependency a second time, without the cache.
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app

# observability.md §4: the OpenTelemetry Java agent, attached below via JAVA_TOOL_OPTIONS. A
# runtime artifact fetched at build time, not a Maven dependency — pinned to an exact release
# per conventions.md. ADD (not a manual curl) needs no HTTP client baked into this minimal
# JRE image.
ADD --chmod=644 https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.31.1/opentelemetry-javaagent.jar /opt/opentelemetry-javaagent.jar

RUN useradd --system --create-home --shell /usr/sbin/nologin turnbase \
 && mkdir /app/.secrets && chown turnbase:turnbase /app /app/.secrets
# .secrets holds the generated login signing key (secrets-and-configuration.md §3.1). Compose mounts a volume
# there, and a new volume takes its owner from this directory.
USER turnbase

COPY target/turnbase-platform-*.jar app.jar

# local-environment.md §1: 8080 serves HTTP, WS and game assets; 8081 is management, whose
# bind address (loopback under compose, unset under Kubernetes) is set by
# MANAGEMENT_SERVER_ADDRESS, not baked into the image.
EXPOSE 8080 8081

# observability.md §4. Metrics and logs are deliberately not OTLP here — FR-MET-007's
# Prometheus scrape and §3's Promtail pipeline own those two signals; only traces go through
# this agent. management.otlp.tracing.endpoint/management.tracing.sampling.probability
# (application.yml) carry the same two values for Micrometer's own tracer — the agent's
# variables are the ones that decide where spans from its own auto-instrumentation land.
# IMP-M22-12: application.yml's own default is `local`, for a developer's IDE, and `local` seeds users
# with a known password. An image must never do that unless the deployment asks for it.
ENV SPRING_PROFILES_ACTIVE=production

ENV JAVA_TOOL_OPTIONS="-javaagent:/opt/opentelemetry-javaagent.jar" \
    OTEL_SERVICE_NAME=platform \
    OTEL_EXPORTER_OTLP_ENDPOINT=http://tempo:4317 \
    OTEL_EXPORTER_OTLP_PROTOCOL=grpc \
    OTEL_TRACES_SAMPLER=parentbased_traceidratio \
    OTEL_TRACES_SAMPLER_ARG=0.1 \
    OTEL_METRICS_EXPORTER=none \
    OTEL_LOGS_EXPORTER=none

ENTRYPOINT ["java", "-jar", "app.jar"]
