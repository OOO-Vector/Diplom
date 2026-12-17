# syntax=docker/dockerfile:1
FROM grafana/loki:3.7.11@sha256:a553c31d41ebd82bc676c87835bbfd6d7625b5382d1884fe124fc81de01c3461 AS loki-upstream

FROM golang:1.26.12-alpine@sha256:4d2cf55d41880773be5cf6ad35fbdd53d3555d44e476a7892594482eac973bbe AS loki-build
ENV CGO_ENABLED=0 GOTOOLCHAIN=local GOWORK=off GOFLAGS=-mod=mod GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org
ARG LOKI_REVISION=56f8c86a518e652c21f4d13db10e193b729115d8
RUN apk add --no-cache git
WORKDIR /src
RUN git init -q \
    && git fetch --depth 1 https://github.com/grafana/loki.git "$LOKI_REVISION" \
    && git checkout --detach FETCH_HEAD \
    && test "$(git rev-parse HEAD)" = "$LOKI_REVISION"
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    set -eu; \
    go get golang.org/x/net@v0.64.0; \
    grep -Fxq 'golang.org/x/net v0.64.0 h1:53ifrhEzp+ONK30skBCpjs0ucZyn/eIpWUhqQQjrFNM=' go.sum; \
    grep -Fxq 'golang.org/x/net v0.64.0/go.mod h1:gOcQcV4PHo2QhD63hJ2d6hB5KrznRWNqYXmFsfIVSWc=' go.sum; \
    go mod verify; \
    prefix=github.com/grafana/loki/v3/pkg/util/build; \
    go build -mod=readonly -buildvcs=true -trimpath -tags netgo \
        -ldflags "-s -w -X $prefix.Version=3.7.11 -X $prefix.Revision=$LOKI_REVISION -X $prefix.Branch=release-3.7.x" \
        -o /out/loki ./cmd/loki; \
    go version -m /out/loki | tee /tmp/loki-buildinfo; \
    sha256sum go.mod go.sum

FROM loki-upstream AS loki
LABEL org.opencontainers.image.source="https://github.com/grafana/loki" \
      org.opencontainers.image.revision="56f8c86a518e652c21f4d13db10e193b729115d8"
COPY --from=loki-build /out/loki /usr/bin/loki
