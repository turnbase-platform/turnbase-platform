# SandboxesNotWatched

A Game Host cannot ask the sandbox launcher how its games are doing.

## What players notice

Usually no new game starts on this Game Host, because the same launcher starts them. Worse for us: a forbidden call would raise no alert.

## Check

1. Is the launcher running? `docker compose ps game-sandbox`, or the `sandbox` container of the Game Host's pod.
2. `docker compose logs --tail 200 game-sandbox`. After an update of the host, "permission denied" can mean that the AppArmor profile is not
   loaded.

## Fix

Start the launcher again: `docker compose restart game-sandbox`. Games in progress on it start again from their last saved state. If it does not
come back, stop this Game Host, so that rooms go to one that is watched.
