# WalArchivingStuck

PostgreSQL has had changes for more than ten minutes that it cannot hand over to the backup store.

## What players notice

Nothing yet. A lost server would now cost every change since then. PostgreSQL also keeps each file until it is handed over, so in the end the
disk fills up and the platform stops.

## Check

1. `docker compose logs --tail 50 postgres`. Look for `archive command failed` and the line above it.
2. How much has piled up: `docker compose exec postgres sh -c 'du -sh $PGDATA/pg_wal'`, and what is left on the disk: `df -h`.
3. Does the store answer? `docker compose logs --tail 20 backup` says "a store does not answer" if not.

## Fix

Get the store, the network or the credential working again. PostgreSQL then hands over everything by itself, the oldest first.

Never delete files in `pg_wal`. If the disk is nearly full and the store stays away, make room elsewhere, or stop the platform before the
database stops by itself.
