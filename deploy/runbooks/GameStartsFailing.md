# GameStartsFailing

More than a fifth of the game starts of the last ten minutes failed, and at least two did.

## What players notice

The host presses *Start game* and is told that it did not work. The room stays in its lobby and can try again.

## Check

Look at *How game starts end* on the *Reliability* dashboard. The reason says where to look:

- `NO_HOST_AVAILABLE`: no Game Host is registered and free. See [ServiceDown](ServiceDown.md), or start more of them.
- `HOST_UNRESPONSIVE`: a Game Host was chosen and did not answer in time. It is overloaded, or the network between them is broken.
- `SESSION_CREATION_FAILED`: the Game Host answered that the game could not start. Its log has the cause under the same `sessionId`; the platform
  logs `Session creation failed`.

## Fix

One game only: the bundle is at fault, not the platform. All games: start with the Game Host and its sandbox launcher
(`docker compose restart game-sandbox gamehost`). The artifact store must be up too, because bundles are loaded from it.
