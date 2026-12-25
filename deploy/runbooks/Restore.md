# Restore

How to put the platform back from its backup. Not an alert: a procedure for the day when the server, its disk or its data is gone.

**You need** the private key (`private.asc`, from your password manager) and access to the backup store. Without the key no backup can be read,
and nobody can make a new one that fits.

**You lose** at most about the last five minutes. Everybody has to log in again, guests lose their account, and games in progress go back to
the lobby.

## First decide

| What happened | What to do |
|---|---|
| The server or its disk is gone | [A new server](#a-new-server) |
| Somebody or something destroyed data, the server is fine | [Back to a moment](#back-to-a-moment) |
| The platform is down, the data is there | No restore. Start at [ServiceDown](ServiceDown.md) |

## A new server

1. Set the server up as before, with the same Compose files. New passwords are fine: the restore puts them into the database. Start nothing.
2. Set `TURNBASE_BACKUP_*` in `.env` to the backup store, and put `public.asc` where `TURNBASE_BACKUP_PUBLIC_KEY_FILE` says.
3. Run, in the repository:

   ```bash
   export COMPOSE_FILE=...   # the same files as for `docker compose up`, separated by colons
   deploy/backup/restore.sh --private-key /path/to/private.asc
   ```

4. Remove the private key from the server.

## Back to a moment

Find the last good moment, in UTC. The logs in Grafana help. Then:

```bash
deploy/backup/restore.sh --private-key /path/to/private.asc --at 2026-12-31T23:59:00Z --replace
```

Everything after that moment is gone for everybody, not only the damage. The old database is kept in a volume of its own, whose name the script
prints. Remove it when nobody needs it any more: it holds personal data.

**Was it the wrong moment?** Run it again with another `--at` and with `--timeline`: each restore starts a new history, and the changes that
the first restore dropped are only in the old one. The first restore of a database made timeline 2, so `--timeline 1` is the original.

## Afterwards

1. Log in and start a game.
2. The script warns about games whose files were not copied before the loss. Upload those again.
3. `docker compose logs backup` must say "the full copy is done" after a few minutes. From then on the new server is backed up.
4. Whoever deleted their account since the backup is deleted again by the script. A deletion in the last minute before the loss may be missing.
   If somebody asks, they can delete it once more.

## When it does not work

| The script says | Meaning |
|---|---|
| "Is this the right private key?" | The key belongs to other backups, or the store sends damaged files. Nothing was started |
| "backups of more than one database" | The store holds an older installation too. Choose with `--database`; the newest is usually the one |
| "no full copy fits" | The moment lies before the oldest copy, about 29 days ago |
| "the time must lie before the last change that was saved" | `--at` is later than the backup reaches. Leave it out to get everything |
| "the volume holds a database" | This server is not empty. `--replace`, if it really is to be replaced |

Every step can be repeated. A log is in `target/restore-<time>/`.

## Practise

`deploy/backup/test/round-trip.sh` does all of this with throwaway data on one machine, and the pipeline runs it for every change. It does not
prove that *your* key opens *your* backups. Try that a few times a year: restore on a spare machine, with a credential for the store that can
only read.
