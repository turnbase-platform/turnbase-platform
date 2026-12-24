# DbPoolSaturated

A platform instance has used more than 8 of its 10 database connections for two minutes. New requests are about to wait for one.

## What players notice

Creating and joining rooms becomes slow and then fails, before anything else does.

## Check

1. *PostgreSQL* dashboard: is a query slow, or is somebody holding a lock?
2. If the queries are quick, there are simply many players: compare the request rate with the load-test limits in the `turnbase` repository.

## Fix

A lock that does not end: find its session with
`SELECT pid, state, now() - xact_start AS age, query FROM pg_stat_activity ORDER BY age DESC NULLS LAST;` and end it with
`SELECT pg_terminate_backend(<pid>);`. Real load: add a platform instance, each brings its own 10 connections. Mind `max_connections` (50) of the
server: three instances and the operators fit, five do not.
