# HighLatencyP95

One request in twenty takes longer than a second.

## What players notice

Pages open slowly. Moves in a game travel another way and may still be quick.

## Check

1. *PostgreSQL* dashboard: are connections waiting, or did one query become slow? The database is what gets busy first under load.
2. *JVM and Database* dashboard: long garbage-collection pauses?
3. In Tempo, open a slow request and see which step took the time.

## Fix

Many connections waiting: see [DbPoolSaturated](DbPoolSaturated.md). One slow query: it needs an index or a rewrite; `EXPLAIN` it. Simply many
players: add a platform instance.
