# HighErrorRate

More than 1% of the requests to a service ended in a server error over the last five minutes.

## What players notice

Some pages or actions fail; trying again may help.

## Check

1. Do [PostgresDown](PostgresDown.md), [RedisDown](RedisDown.md) or [DbPoolSaturated](DbPoolSaturated.md) fire as well? They are the usual cause.
2. In Loki: `{service="platform", level="ERROR"}`. The `trace_id` in a line opens the trace, which shows the step that failed.
3. Did it start with a release?

## Fix

Fix the cause found above. After a bad release, go back to the previous image: migrations only add, so the older version still runs.
