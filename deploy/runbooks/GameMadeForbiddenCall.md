# GameMadeForbiddenCall

A game asked the system for something that no game needs, and its sandbox killed it. This is an attack, or a library that does something
very unusual. The sandbox held.

## What players notice

That room lost its running game process; the platform tries it again and gives the game up after a few failures.

## Check

1. The alert names the game, the version and the system call. The *Game Sandboxes* dashboard shows whether it keeps happening.
2. In Loki, search the Game Host's log for `Sandbox died`; it has the `sessionId` too.
3. Who uploaded it? `curl -u <admin> http://127.0.0.1:8081/admin/games/<gameId>`.

## Fix

Take the game out until it is understood. There is no command for this yet, so do it in the database, as `turnbase_owner`:
`UPDATE game SET archived_at = now() WHERE game_id = '<gameId>';`. It leaves the catalogue and no new room can choose it. Keep its bundle and the
log lines as evidence. If you have any reason to think that a sandbox did not hold, stop the Game Host first and ask questions later.
