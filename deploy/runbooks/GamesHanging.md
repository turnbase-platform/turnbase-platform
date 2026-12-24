# GamesHanging

A game did not answer a move in time and its sandbox was destroyed.

## What players notice

The move fails after a few seconds and is tried again; the game is given up if it keeps happening.

## Check

1. In Loki, search the Game Host's log for `Sandbox destroyed` with `TIMEOUT`. One game, or several?
2. Several different games at once: the machine is overloaded, not the games. Check the processor.

## Fix

One game: an endless loop or a very slow calculation; tell its developer. Overload: fewer rooms on this Game Host, or another Game Host.
