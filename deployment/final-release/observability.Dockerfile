# syntax=docker/dockerfile:1
FROM grafana/loki:3.7.11@sha256:a553c31d41ebd82bc676c87835bbfd6d7625b5382d1884fe124fc81de01c3461 AS loki-upstream
FROM prom/prometheus:v3.13.7@sha256:488a1fc66cd803b15e2dd4b05d501aa36bb29a6cc933be7ade483576968dc4b8 AS prometheus-upstream
FROM prom/alertmanager:v0.35.1@sha256:9c6c44a21180ab1aad3e3dd94a868ff0ac1870304414593d14bca5066eecf77d AS alertmanager-upstream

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

# Preserve the complete upstream binaries (including their embedded UIs) and
# replace the unidentifiable BusyBox base with a supported APK-inventoried base.
FROM alpine:3.24.4@sha256:0f49f331d9212aff11b932863be4eb01cdf962969aa86dab7d1ee21ac6f5f52b AS monitor-base
RUN apk upgrade --no-cache && apk add --no-cache ca-certificates

FROM monitor-base AS prometheus
LABEL org.opencontainers.image.source="https://github.com/prometheus/prometheus" \
      org.opencontainers.image.revision="8d4afb1da02452495817b84b30206c3ef13415e2"
COPY --from=prometheus-upstream /bin/prometheus /bin/promtool /bin/
COPY --from=prometheus-upstream /etc/prometheus/prometheus.yml /etc/prometheus/
COPY --from=prometheus-upstream /LICENSE /NOTICE /
RUN install -d -o 65534 -g 65534 /prometheus
USER 65534:65534
WORKDIR /prometheus
EXPOSE 9090
VOLUME ["/prometheus"]
ENTRYPOINT ["/bin/prometheus"]
CMD ["--config.file=/etc/prometheus/prometheus.yml", "--storage.tsdb.path=/prometheus"]

FROM monitor-base AS alertmanager
LABEL org.opencontainers.image.source="https://github.com/prometheus/alertmanager" \
      org.opencontainers.image.revision="cc2a702d3833dcdb115465827b2820cdef8a0a38"
COPY --from=alertmanager-upstream /bin/alertmanager /bin/amtool /bin/
COPY --from=alertmanager-upstream /etc/alertmanager/alertmanager.yml /etc/alertmanager/
RUN install -d -o 65534 -g 65534 /alertmanager
USER 65534:65534
WORKDIR /alertmanager
EXPOSE 9093
VOLUME ["/alertmanager"]
ENTRYPOINT ["/bin/alertmanager"]
CMD ["--config.file=/etc/alertmanager/alertmanager.yml", "--storage.path=/alertmanager"]
