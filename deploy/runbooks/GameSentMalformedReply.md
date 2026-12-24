# GameSentMalformedReply

A game sent something that is not a valid reply, and its sandbox was destroyed. The SDK writes the replies, so a game has to go around it to
do this: treat it as an attack until you know better.

## What players notice

That room lost its running game process; the platform tries it again and gives the game up after a few failures.

## Check

1. In Loki, search the Game Host's log for `Sandbox destroyed` with `MALFORMED_REPLY`: it names the game and the session.
2. Did the SDK or the Game Host change just before? A mismatch between them would hit every game at once.

## Fix

One game: as for [GameMadeForbiddenCall](GameMadeForbiddenCall.md). Every game after a release: go back to the previous Game Host image.
