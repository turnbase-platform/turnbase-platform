# ReconciliationRepairsPersist

Every minute a job looks for rooms and sessions that disagree and repairs them. It should find nothing. Either it repaired something on more
than three runs in a row, or a room has been In Progress without a game for ten minutes and the job cannot get it out.

## What players notice

In the first case nothing: the repairs work. In the second, the players of that room are stuck.

## Check

The `duty` in the alert, and on the *Room Lifecycle* dashboard, says what is being repaired:

- `b`: Redis holds the state of a game that no room plays any more. Something ends games without cleaning up.
- `c`: a room was In Progress without a game and was put back into its lobby. Something ends games without telling the room.
- `f`: ownership keys of closed rooms were left in Redis.

In Loki, search the platform's log for `reconciliation`; each repair names its `roomId` or `sessionId`. Search for that id to see what
happened to it before.

## Fix

After a crash or a lost Redis this ends by itself. Otherwise it is a defect: the log lines before the repair show which path missed a step, so
report them. `turnbase_job_aborted_total` rising means that the job stops itself because Redis or a Game Host cannot be reached; fix that first.
