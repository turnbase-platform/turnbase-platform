# GameSessionFailureRate

Running games were ended because the same move kept failing, and they are more than 1% of the active ones. On a small platform one game is
enough.

## What players notice

Those players are told that the game met an error and could not continue, and are back in their lobby. The game is lost.

## Check

1. In Loki, search the platform's log for `Game failure`: `sessionId` and `kind` say which game it was and what went wrong.
2. Look at the *Game Sandboxes* dashboard at the same time: a killed or hanging sandbox has its own alert.
3. One game id: a defect in that game. Many: a Game Host in trouble.

## Fix

A defect in a game is fixed by a new version of the game; tell its developer the `kind`, the message and the version. If a Game Host fails
every game, restart it: its games move to another one or resume when it is back.
