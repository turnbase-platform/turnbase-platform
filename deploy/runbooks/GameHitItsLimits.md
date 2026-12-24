# GameHitItsLimits

A game used all the memory it is allowed and was killed.

## What players notice

That room's game is tried again and given up if it keeps happening.

## Check

1. The alert names the game and the version. `heap-full` means that its Java objects grew too much, `limit-exceeded` that the whole process did.
2. *Memory* on the *Game Sandboxes* dashboard: does it climb steadily (a leak), or jump (one huge move)?

## Fix

This is the game's fault: tell its developer. The limit protects the other games on the machine, so do not raise it for one of them. If it happens
all the time, take the game out as described in [GameMadeForbiddenCall](GameMadeForbiddenCall.md).
