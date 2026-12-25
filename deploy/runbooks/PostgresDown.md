# PostgresDown

The exporter cannot open a connection to PostgreSQL. Either the server is down, or it refuses the monitoring role.
The alert also fires when the server hangs: the exporter then hangs too, and the platform waits for connections in vain.

## What players notice

Everything that is stored fails: login, creating, joining and starting rooms. The platform keeps running and recovers by itself when the
database is back.

## Check

1. Is it running and accepting? `docker compose ps postgres`, then `docker compose exec postgres pg_isready -U turnbase_owner -d turnbase`.
2. If it accepts, the exporter's own login is the problem: `docker compose logs postgres-exporter`. "password authentication failed" means the
   monitoring password changed without the setup step running again.
3. If it does not, read `docker compose logs --tail 200 postgres`. A full disk ("No space left on device") is the usual cause.

## Fix

Start it: `docker compose up -d postgres`. It replays its journal first, so give it a minute after a crash and do not stop it meanwhile. A
full disk: make room outside the data directory; never delete files inside it. Wrong monitoring password: run
`docker compose up -d` again with both files, which runs the setup step.
