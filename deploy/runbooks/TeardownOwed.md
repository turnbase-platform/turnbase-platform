# TeardownOwed

A game ended, and for more than 15 minutes its Game Host has not confirmed that it removed it.

## What players notice

Nothing yet. The sandbox may still hold memory, and with enough of them the Game Host runs out of room for new games.

## Check

1. *Teardowns owed* on the *Room Lifecycle* dashboard: one, or a growing number?
2. In Loki, search the platform's log for `TerminateSession`: it names the session, the Game Host and the error.
3. Is that Game Host there and healthy? See [ServiceDown](ServiceDown.md).

## Fix

The platform tries again by itself, less and less often. Restarting the Game Host in question ends all its sandboxes, and the next attempt then
succeeds; the games in progress on it move or resume.
