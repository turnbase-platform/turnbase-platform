# Runbooks

**The data is gone?** [Restore](Restore.md).

One page for each alert in [alert-rules.yml](../helm/turnbase/files/alert-rules.yml): what it means, what players notice, how to check and how to
fix it. Each alert links to its page. [check.sh](check.sh) fails the build for an alert without a page, or a page without an alert.

The commands are for the Docker Compose stack and are run in `deploy/compose`, with both files where monitoring is on:
`docker compose -f docker-compose.yml -f docker-compose.observability.yml ...`. In Kubernetes use `kubectl` on the resource of the same name.
Dashboards and logs (Loki) are in Grafana, port 3000.

| Something is down | Games go wrong | It is slow or fails | A game misbehaves | Backups |
|---|---|---|---|---|
| [ServiceDown](ServiceDown.md) | [GameStartsFailing](GameStartsFailing.md) | [HighErrorRate](HighErrorRate.md) | [GameMadeForbiddenCall](GameMadeForbiddenCall.md) | [BackupTooOld](BackupTooOld.md) |
| [PostgresDown](PostgresDown.md) | [GameSessionFailureRate](GameSessionFailureRate.md) | [HighLatencyP95](HighLatencyP95.md) | [GameSentMalformedReply](GameSentMalformedReply.md) | [WalArchivingStuck](WalArchivingStuck.md) |
| [RedisDown](RedisDown.md) | [ReconciliationRepairsPersist](ReconciliationRepairsPersist.md) | [DbPoolSaturated](DbPoolSaturated.md) | [GameHitItsLimits](GameHitItsLimits.md) | [BackupChainBroken](BackupChainBroken.md) |
| [SandboxesNotWatched](SandboxesNotWatched.md) | [TeardownOwed](TeardownOwed.md) | | [GamesHanging](GamesHanging.md) | [BackupsNotWatched](BackupsNotWatched.md) |

When several fire at once, start at the left: a database that is down raises most of the others.
