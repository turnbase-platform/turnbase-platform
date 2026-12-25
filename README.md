# turnbase-platform

> Part of [TurnBase](https://github.com/turnbase-platform/turnbase), a platform for turn-based multiplayer games — this is the Platform Monolith. Start at the [umbrella README](https://github.com/turnbase-platform/turnbase#readme).

TurnBase Platform Monolith — Spring Boot 4.1+ on Java 21, packaged by feature
([ADR-0014](https://github.com/turnbase-platform/turnbase/blob/master/docs/decisions/0014-modular-monolith-spring-modulith.md)). Ships as the Docker image
`turnbase/platform`.

## Build

```bash
./mvnw verify                      # Spotless, Error Prone + NullAway, Modulith verification, tests, coverage
./mvnw verify -Pintegration         # + Testcontainers-backed integration tests
./mvnw spotless:apply              # before opening a PR, not after CI rejects it
```

Toolchain is pinned in `.sdkmanrc` (Temurin 21). Enable the local fast-fail once per clone:

```bash
git config core.hooksPath .githooks
```

**Bootstrap only:** `turnbase-common` has no tagged release yet, so `<turnbase-common.version>` pins
its current development version. Install it locally before building here:

```bash
cd ../turnbase-common && ./mvnw install -DskipTests
```

This step (and the equivalent one in CI) goes away the day `turnbase-common` is first tagged and the
version property here is bumped to the real release (`conventions.md` §5, IMP-GATE-07).

## Package layout

Root package `io.turnbase.platform`, packaged by feature:

```
common/  account/  session/  social/  room/  chat/
game/    catalog/  upload/   history/ notification/  admin/
```

`ApplicationModules.of(TurnBaseApplication.class).verify()` fails the build when one feature reaches
into another's internals, or when two features form a cycle. See `CLAUDE.md` for how to read a
Modulith failure.

## Run it

```bash
./mvnw spring-boot:run
```

`8080` serves HTTP/WebSocket/game assets; `8081` is the management port (health, readiness,
liveness). Readiness does not depend on the Game Host — see `local-environment.md` §3.

The whole stack: `make up`. With automatic backups: `make up-backup`, and [`Restore.md`](deploy/runbooks/Restore.md) says how to get them back. Every game runs in a gVisor sandbox of its own
([ADR-0023](https://github.com/turnbase-platform/turnbase/blob/master/docs/decisions/0023-every-game-in-its-own-gvisor-sandbox.md)),
started by the `game-sandbox` service. On a Linux machine with AppArmor, load its profile once per boot, or that service
does not start: `sudo apparmor_parser -r deploy/compose/sandbox/apparmor`. `deploy/compose/sandbox/` and
`deploy/helm/turnbase/files/sandbox-seccomp.json` are copies from `turnbase-game-host`; do not edit them here.

## Third-party licences

What this repository distributes is audited for its dependencies' licences (allowed families:
`docs/implementation/conventions.md` §6 *Third-party licences*). The report is generated, not committed:

```bash
./mvnw org.codehaus.mojo:license-maven-plugin:2.8.0:add-third-party -Dlicense.excludedScopes=test,provided
# -> target/generated-sources/license/THIRD-PARTY.txt
```

## Layout

See [`ARCHITECTURE.md`](ARCHITECTURE.md).

## Licence

Apache-2.0, see [`LICENSE`](LICENSE).
