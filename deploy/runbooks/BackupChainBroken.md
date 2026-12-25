# BackupChainBroken

A file is missing in the row of changes that follows a full copy. A restore can go up to the hole, not past it, until the next full copy.

## What players notice

Nothing.

## Check

`docker compose logs --tail 100 backup | grep missing` names the file.

## Fix

1. Is the file still on the server? `docker compose exec postgres ls /var/lib/postgresql/data/pg_wal`. Then hand it over:
   `docker compose exec -u postgres postgres archive-wal /var/lib/postgresql/data/pg_wal/<file>`.
2. Was it deleted in the store? The store keeps deleted files for 30 days: bring the old version back with the store's own administrator
   account. The server's account cannot delete, so find out who did.
3. Otherwise make a new full copy, which starts a new row:
   `docker compose exec backup bash -c '. backup-env; use_database "$(database_id)"; wal-g backup-push "$PGDATA" --full'`. The alert stays
   until the copies before the hole are 25 days old. Silence it in Alertmanager until then, and note that a restore to a moment between the
   hole and the new copy is not possible.
