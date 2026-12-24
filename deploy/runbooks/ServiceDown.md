# ServiceDown

A service named in the alert has not answered Prometheus for a minute.

## What players notice

- `platform`: nobody can log in, open the lobby or make a move. Games in progress are kept: players reconnect once it is back.
- `gamehost`: no game can start. A game in progress continues on another Game Host, or waits for this one if it is the only one.
- `postgres-exporter`, `redis-exporter`: players notice nothing, but the alerts and dashboards for that database are blind.

## Check

1. Is it running? `docker compose ps -a`, or `kubectl get pods`. Look at the exit code: 137 usually means it ran out of memory.
2. Read its last lines: `docker compose logs --tail 200 <service>`, or `kubectl logs --previous <pod>`.
3. If [PostgresDown](PostgresDown.md) or [RedisDown](RedisDown.md) fires as well, start there: the platform needs both.

## Fix

Start it again: `docker compose up -d <service>`, or delete the pod in Kubernetes. If the Game Host does not start with Compose because the
platform is unhealthy, run `docker compose restart platform` first. If it stops again, the log says why. After a bad
release, go back to the previous image. Out of memory: give the container more, then look at the JVM panels for what grew.
