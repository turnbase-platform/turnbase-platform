# RedisDown

The exporter cannot reach Redis, which holds the state of the running games and which instance owns which room.

## What players notice

No move can be made and no game can start; the page says that the server is not reachable. The state is written to disk every second, so games continue afterwards; the last moves may
have to be made again.

## Check

1. Is it running? `docker compose ps redis`, then `docker compose logs --tail 200 redis`.
2. "OOM command not allowed" in the platform's log means Redis is full and refuses writes. That is on purpose: it must never throw state away.
   The *Redis by concern* dashboard shows the memory.

## Fix

1. Start it: `docker compose up -d redis`.
2. Then wait. After more than 10 seconds without Redis the platform gives up every room for safety, ends its own process once Redis is back,
   and is started again. Players are back in their games after about half a minute.
3. Still nobody can join a room after two minutes? `docker compose ps` shows whether the platform came back, and `docker compose up -d` starts
   whatever did not.

Never answer a full Redis with an eviction
policy or `FLUSHALL`: both destroy running games. Give it more memory instead. If its data was lost, the reconciliation job closes what cannot
be saved, which can take a few minutes and may raise [ReconciliationRepairsPersist](ReconciliationRepairsPersist.md).
