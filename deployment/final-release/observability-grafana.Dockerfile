# syntax=docker/dockerfile:1
FROM golang:1.27.5-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS grafana-server-build
ENV CGO_ENABLED=0 GOTOOLCHAIN=local GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org
RUN apk add --no-cache git bash make
COPY observability-build.sh /usr/local/bin/observability-build
WORKDIR /src
ARG REVISION=4382f47d9e675888cc1d547a3c6dd559b255a358
RUN bash /usr/local/bin/observability-build fetch_source grafana/grafana "$REVISION" \
    && go mod edit -require=golang.org/x/net@v0.64.0
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    go mod download -json golang.org/x/net@v0.64.0 > /tmp/x-net.json \
    && grep -Fq 'h1:53ifrhEzp+ONK30skBCpjs0ucZyn/eIpWUhqQQjrFNM=' /tmp/x-net.json \
    && go mod verify \
    && test "$(go list -m -f '{{.Version}}' golang.org/x/net)" = v0.64.0 \
    && GOFLAGS=-mod=readonly COMMIT_SHA="$REVISION" BUILD_BRANCH=v13.4.0 \
       SOURCE_DATE_EPOCH="$(git show -s --format=%ct HEAD)" make build-go GO_BUILD_TAGS=oss WIRE_TAGS=oss \
    && go version -m bin/grafana \
    && sha256sum go.mod go.sum go.work go.work.sum

FROM grafana/grafana:13.4.0@sha256:39ea0b320e028714b493a24fe8b3fc6223bbced72c3af22016fa485e74c0d2f5 AS grafana-vendor-plugins
FROM grafana/grafana:13.4.0-slim@sha256:9003ef9a2adfe01f4a126ab9ab798610484d60f5714d567a6fd913bdff824add AS grafana-os
USER root
RUN apk upgrade --no-cache busybox busybox-binsh ssl_client libcrypto3 libssl3 \
    && for package in busybox busybox-binsh ssl_client libcrypto3 libssl3; do \
        minimum=1.37.0-r33; \
        case "$package" in libcrypto3|libssl3) minimum=3.5.10-r0 ;; esac; \
        installed="$(apk info -v "$package" | sed "s/^$package-//")"; \
        test -n "$installed" && test "$(apk version -t "$installed" "$minimum")" != '<' || exit 1; \
        printf '%s %s\n' "$package" "$installed"; \
    done
USER 472

FROM grafana-os AS grafana
LABEL org.opencontainers.image.source="https://github.com/grafana/grafana" \
      org.opencontainers.image.revision="4382f47d9e675888cc1d547a3c6dd559b255a358"
COPY --from=grafana-server-build /src/bin/grafana /usr/share/grafana/bin/grafana
# Preserve the exact signed vendor packages, including the frontend-only Canvas panel.
COPY --from=grafana-vendor-plugins /usr/share/grafana/data/plugins-bundled/canvas/ /usr/share/grafana/data/plugins-bundled/canvas/
COPY --from=grafana-vendor-plugins /usr/share/grafana/data/plugins-bundled/loki/ /usr/share/grafana/data/plugins-bundled/loki/
COPY --from=grafana-vendor-plugins /usr/share/grafana/data/plugins-bundled/prometheus/ /usr/share/grafana/data/plugins-bundled/prometheus/
COPY --from=grafana-vendor-plugins /usr/share/grafana/data/plugins-bundled/tempo/ /usr/share/grafana/data/plugins-bundled/tempo/
ENV GF_PLUGINS_PREINSTALL_DISABLED=true \
    GF_PLUGINS_PREINSTALL_AUTO_UPDATE=false \
    GF_PLUGINS_PUBLIC_KEY_RETRIEVAL_DISABLED=true
RUN grafana server -v | grep -Fq '13.4.0'
