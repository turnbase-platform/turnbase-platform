# BackupTooOld

One part of the backup has not been renewed in time. `part` says which: `database` (a full copy every day), `game-files` or `deletions` (both
every minute).

## What players notice

Nothing. But if the server were lost now, more than the last five minutes would be gone, or a restore would take much longer.

## Check

1. `docker compose logs --tail 50 backup`. Each failed step says so, and why.
2. "a store does not answer": the backup store is down, or its credential no longer works. Then [WalArchivingStuck](WalArchivingStuck.md)
   fires too.
3. Only `database`: is there space on the disk (`df -h`)? Did the copy start and fail ("the full copy failed")?

## Fix

Repair what the log names. The process tries again by itself: every minute, and the full copy every ten minutes. To make it try at once:
`docker compose restart backup`.
