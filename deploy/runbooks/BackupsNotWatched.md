# BackupsNotWatched

The database archives its changes, but the `backup` container gives Prometheus no numbers. The other backup alerts are blind.

## What players notice

Nothing.

## Check

1. `docker compose ps backup`. Is it running?
2. `docker compose logs --tail 50 backup`.
3. `docker compose exec backup cat /run/metrics/metrics.txt` shows what Prometheus should get.

## Fix

`docker compose up -d backup`, with `docker-compose.backup.yml` among the files. The daily copy, the game files and the list of deleted
accounts are its work, so all three stand still while it is down. Archiving goes on without it.
