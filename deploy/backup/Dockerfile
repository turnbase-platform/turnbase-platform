# The database with continuous backup, the job beside it and the restore: one image, because all three need the
# same PostgreSQL and the same WAL-G (ADR-0025). `turnbase/backup:dev` in Compose.
FROM golang:1.27-alpine AS wal-g
RUN apk add --no-cache git
# The project publishes no binary for Alpine. The commit is checked, because a tag can be moved.
RUN git clone -q --depth 1 --branch v3.0.10 https://github.com/wal-g/wal-g /src
WORKDIR /src
RUN test "$(git rev-parse HEAD)" = c4f30d45e0ff829df1ca68033992e48c16051fcc
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o /wal-g ./main/pg

# Makes the key pair (`make backup-key`). Never part of a running stack.
FROM alpine:3.22 AS keygen
RUN apk add --no-cache gnupg
COPY bin/new-key /usr/local/bin/
USER nobody
ENTRYPOINT ["new-key"]

FROM pgsty/mc:RELEASE.2026-09-16T00-00-00Z AS mc

FROM postgres:16-alpine
RUN apk add --no-cache jq busybox-extras
COPY --from=wal-g /wal-g /usr/local/bin/wal-g
COPY --from=mc /usr/bin/mc /usr/local/bin/mc
COPY bin/archiving-postgres bin/archive-wal bin/backup-env bin/backup-loop bin/restore-data /usr/local/bin/
# Where restore-data keeps the old database: a new volume takes its owner from here.
RUN install -d -o postgres -g postgres -m 700 /previous
ENTRYPOINT ["archiving-postgres"]
CMD ["postgres"]
