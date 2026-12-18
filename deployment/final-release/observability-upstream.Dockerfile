# syntax=docker/dockerfile:1
FROM golang:1.27.5-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS go-build
ENV CGO_ENABLED=0 GOTOOLCHAIN=local GOWORK=off GOFLAGS=-mod=mod GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org
RUN apk add --no-cache git bash curl gzip
COPY observability-build.sh /usr/local/bin/observability-build
WORKDIR /src

FROM alpine:3.24.4@sha256:0f49f331d9212aff11b932863be4eb01cdf962969aa86dab7d1ee21ac6f5f52b AS monitor-base
RUN apk upgrade --no-cache && apk add --no-cache ca-certificates

FROM grafana/alloy:v1.23.0@sha256:482fa9d30ae826d1ad5379d9ce4977776f3189b3b1f8375586baa0aa540255c4 AS alloy-vendor

FROM grafana/alloy-build-image:v0.1.40@sha256:475ef033a339fd7974a9772965d1fddbaf7288aa71e8d95ce0ee7280a2dbd501 AS alloy-build
ENV GOTOOLCHAIN=local GOWORK=off GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org
ARG REVISION=79c9f9a8a312938a5652662fea82b92b7e69f752
COPY observability-build.sh /usr/local/bin/observability-build
WORKDIR /src/alloy
RUN bash /usr/local/bin/observability-build fetch_source grafana/alloy "$REVISION"
RUN --mount=type=cache,target=/root/.npm,sharing=locked \
    cd internal/web/ui && npm ci --no-audit --no-fund && npm run build
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    test "$(go env GOVERSION)" = go1.27.5 \
    && GOFLAGS=-mod=mod bash /usr/local/bin/observability-build patch_modules \
    && GOFLAGS="-mod=readonly -buildvcs=true" RELEASE_BUILD=1 VERSION=v1.23.0 SKIP_UI_BUILD=1 \
       GO_TAGS="netgo embedalloyui promtail_journal_enabled" make alloy \
    && go version -m build/alloy

FROM alloy-vendor AS alloy
LABEL org.opencontainers.image.source="https://github.com/grafana/alloy" \
      org.opencontainers.image.revision="79c9f9a8a312938a5652662fea82b92b7e69f752"
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade login passwd \
    && for package in login passwd; do \
        dpkg --compare-versions "$(dpkg-query -W -f='${Version}' "$package")" ge '1:4.13+dfsg1-4ubuntu3.4' || exit 1; \
    done \
    && rm -rf /var/lib/apt/lists/*
COPY --from=alloy-build --chown=473:473 /src/alloy/build/alloy /usr/bin/alloy

FROM grafana/tempo:2.10.11@sha256:8f655ca7fbf0ce41c32e5a268cbe4daef123ec66b8f69804e862591c0e3cd499 AS tempo-vendor

FROM go-build AS tempo-build
ARG REVISION=81b03def2c89a82c65402ac338ec5bfa943da85b
COPY tempo-collector-receivers.patch /tmp/tempo-collector-receivers.patch
COPY tempo-collector-modules.txt /tmp/tempo-collector-modules.txt
RUN bash /usr/local/bin/observability-build fetch_source grafana/tempo "$REVISION" \
    && git fetch --depth 1 https://github.com/grafana/tempo.git refs/tags/v2.10.11:refs/tags/v2.10.11 \
    && test "$(git rev-parse refs/tags/v2.10.11)" = 8864aab8094d23e31cb148d16cd1d46f2556d520 \
    && test "$(git rev-parse 'refs/tags/v2.10.11^{commit}')" = "$REVISION" \
    && git apply --check /tmp/tempo-collector-receivers.patch \
    && git apply /tmp/tempo-collector-receivers.patch
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    xargs -r bash /usr/local/bin/observability-build patch_modules < /tmp/tempo-collector-modules.txt \
    && mkdir -p /out/evidence \
    && xargs -r go mod download < /tmp/tempo-collector-modules.txt \
    && go list -mod=mod -deps ./cmd/tempo > /out/evidence/packages.txt \
    && go mod verify \
    && go list -mod=readonly -m -f '{{.Path}}@{{.Version}}' all > /out/evidence/modules.txt \
    && sort /tmp/tempo-collector-modules.txt > /tmp/expected \
    && grep -Fx -f /tmp/expected /out/evidence/modules.txt | sort | diff -u /tmp/expected - \
    && cp go.mod go.sum /out/evidence/ \
    && (cd /out/evidence && sha256sum go.mod go.sum > mod.sha256) \
    && printf '%s\n' \
        'e0c68afd7b82f18cb4a130122de67530c8f8849344289aab6e223c24c8b8936e  go.mod' \
        'b5d005e723676696ac8d81609032f2a559c1cd0619c00cc8aa0e2b8087dda80e  go.sum' \
        | sha256sum -c - \
    && go list -mod=readonly -deps ./cmd/tempo | cmp - /out/evidence/packages.txt \
    && go build -mod=readonly -buildvcs=true -trimpath \
       -ldflags "-s -w -X github.com/prometheus/common/version.Version=2.10.11 -X github.com/prometheus/common/version.Revision=$REVISION" \
       -o /out/tempo ./cmd/tempo \
    && cmp go.mod /out/evidence/go.mod && cmp go.sum /out/evidence/go.sum \
    && go version -m /out/tempo | tee /out/evidence/buildinfo.txt

FROM tempo-build AS tempo-security-test
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    bash -o pipefail -ec 'go test -mod=readonly ./tempodb/backend/s3 -run "^TestSSEConfigEncryptionKeyRedacted$" -count=1 -v \
        | tee /out/evidence/CVE-2026-28377-test.log' \
    && grep -Fq -- '--- PASS: TestSSEConfigEncryptionKeyRedacted' /out/evidence/CVE-2026-28377-test.log \
    && (cd /out/evidence && sha256sum -c mod.sha256)

FROM scratch AS tempo-preflight
COPY --from=tempo-security-test /out/evidence/ /

FROM tempo-vendor AS tempo
LABEL org.opencontainers.image.source="https://github.com/grafana/tempo" \
      org.opencontainers.image.revision="81b03def2c89a82c65402ac338ec5bfa943da85b"
COPY --from=tempo-build /out/tempo /tempo

FROM go-build AS prometheus-build
ARG REVISION=8d4afb1da02452495817b84b30206c3ef13415e2
# Fetch the original signed Go module tag. The compiler derives the version with VCS stamping.
RUN bash /usr/local/bin/observability-build fetch_source prometheus/prometheus "$REVISION" \
    && git fetch --depth 1 https://github.com/prometheus/prometheus.git refs/tags/v0.313.7:refs/tags/v0.313.7 \
    && test "$(git rev-parse refs/tags/v0.313.7)" = 6b702f6ca0ac44be28d168ead449b78bc6f0b9ef \
    && test "$(git rev-parse 'refs/tags/v0.313.7^{commit}')" = "$REVISION" \
    && curl -fsSL --retry 3 https://github.com/prometheus/prometheus/releases/download/v3.13.7/prometheus-web-ui-3.13.7.tar.gz -o /tmp/ui.tgz \
    && echo '02c12ea91c3934730713cb7e6b4d90cc5575c198f86c67009b8e9f1d37794d10  /tmp/ui.tgz' | sha256sum -c - \
    && mkdir /tmp/ui && tar -xzf /tmp/ui.tgz -C /tmp/ui \
    && PREBUILT_ASSETS_STATIC_DIR=/tmp/ui/static bash scripts/compress_assets.sh \
    && rm -rf /tmp/ui /tmp/ui.tgz
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    bash /usr/local/bin/observability-build patch_modules github.com/go-openapi/swag/yamlutils@v0.27.1 \
    && bash /usr/local/bin/observability-build build_monitor 3.13.7 "$REVISION" netgo,builtinassets prometheus promtool

# Reuse the qualified Alpine package base and unchanged runtime entrypoints.

FROM monitor-base AS prometheus
LABEL org.opencontainers.image.source="https://github.com/prometheus/prometheus" \
      org.opencontainers.image.revision="8d4afb1da02452495817b84b30206c3ef13415e2"
COPY --from=prometheus-build /out/prometheus /out/promtool /bin/
COPY --from=prometheus-build /src/documentation/examples/prometheus.yml /etc/prometheus/
COPY --from=prometheus-build /src/LICENSE /src/NOTICE /
RUN install -d -o 65534 -g 65534 /prometheus
USER 65534:65534
WORKDIR /prometheus
EXPOSE 9090
VOLUME ["/prometheus"]
ENTRYPOINT ["/bin/prometheus"]
CMD ["--config.file=/etc/prometheus/prometheus.yml", "--storage.tsdb.path=/prometheus"]

FROM prometheus-build AS prometheus-advisory-test
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    bash -o pipefail -ec 'go test -mod=readonly ./storage/remote -run "^TestDecodeReadRequestTooLarge$" -count=1 -v \
        | tee /out/CVE-2026-42154-test.log' \
    && grep -Fq -- '--- PASS: TestDecodeReadRequestTooLarge' /out/CVE-2026-42154-test.log

FROM scratch AS prometheus-preflight
COPY --from=prometheus-advisory-test /out/CVE-2026-42154-test.log /

FROM go-build AS alertmanager-build
ARG REVISION=cc2a702d3833dcdb115465827b2820cdef8a0a38
RUN bash /usr/local/bin/observability-build fetch_source prometheus/alertmanager "$REVISION" \
    && curl -fsSL --retry 3 https://github.com/prometheus/alertmanager/releases/download/v0.35.1/alertmanager-web-ui-0.35.1.tar.gz -o /tmp/ui.tgz \
    && echo 'c1d5fc13bcfe8acac52993ce77378f60507c04a933182feb99524f948d6b1dd4  /tmp/ui.tgz' | sha256sum -c - \
    && tar -xzf /tmp/ui.tgz -C ui/app \
    && rm /tmp/ui.tgz
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    bash /usr/local/bin/observability-build patch_modules \
    && bash /usr/local/bin/observability-build build_monitor 0.35.1 "$REVISION" netgo alertmanager amtool

FROM monitor-base AS alertmanager
LABEL org.opencontainers.image.source="https://github.com/prometheus/alertmanager" \
      org.opencontainers.image.revision="cc2a702d3833dcdb115465827b2820cdef8a0a38"
COPY --from=alertmanager-build /out/alertmanager /out/amtool /bin/
COPY --from=alertmanager-build /src/examples/ha/alertmanager.yml /etc/alertmanager/
COPY --from=alertmanager-build /src/LICENSE /src/NOTICE /
RUN install -d -o 65534 -g 65534 /alertmanager
USER 65534:65534
WORKDIR /alertmanager
EXPOSE 9093
VOLUME ["/alertmanager"]
ENTRYPOINT ["/bin/alertmanager"]
CMD ["--config.file=/etc/alertmanager/alertmanager.yml", "--storage.path=/alertmanager"]
