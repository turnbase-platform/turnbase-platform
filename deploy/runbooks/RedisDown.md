# RedisDown

The exporter cannot reach Redis, which holds the state of the running games and which instance owns which room.

## What players notice

No move can be made and no game can start. The state is written to disk every second, so games continue afterwards; the last moves may
have to be made again.

## Check

1. Is it running? `docker compose ps redis`, then `docker compose logs --tail 200 redis`.
2. "OOM command not allowed" in the platform's log means Redis is full and refuses writes. That is on purpose: it must never throw state away.
   The *Redis by concern* dashboard shows the memory.

## Fix

1. Start it: `docker compose up -d redis`.
2. **With Compose, then restart the platform:** `docker compose restart platform`. Without Redis for more than 10 seconds it gives up every
   room for safety, and it takes no room again until it is restarted. Kubernetes does this by itself. With Compose the alert clears, but no
   room can be joined and `docker compose ps` shows the platform as unhealthy.
3. Check the Game Host: `docker compose up -d gamehost`. It does nothing if the Game Host is already running.

Never answer a full Redis with an eviction
policy or `FLUSHALL`: both destroy running games. Give it more memory instead. If its data was lost, the reconciliation job closes what cannot
be saved, which can take a few minutes and may raise [ReconciliationRepairsPersist](ReconciliationRepairsPersist.md).
