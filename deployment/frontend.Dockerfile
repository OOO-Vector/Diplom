FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
# An explicit process variable takes precedence over any Vite dotenv file.
RUN VITE_AUTH_MODE=production npm run build

FROM golang:1.26.11-alpine@sha256:ecb67f987aa1a57794c91d19ade7ae0209f2f0f5496aaef9e6ae85ddf92d02ab AS caddy-build
WORKDIR /src
ENV CGO_ENABLED=0 GOTOOLCHAIN=local GOWORK=off GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org
# Keep the stable Caddy source. Select the security dependencies from
# caddyserver/caddy#8368 without bringing in that branch's Caddy code.
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    set -eu; \
    module=github.com/caddyserver/caddy/v2; \
    version=v2.11.9; \
    go mod download -json "$module@$version" > /tmp/caddy-module.json; \
    grep -Fq '"Hash": "0d98caea58f794f88e709b1bef2880996a471bca"' /tmp/caddy-module.json; \
    grep -Fq '"Sum": "h1:bhZtcRKQOq0fuLvEgCdPYvUxXyGn9kzjG4lh2332DTE="' /tmp/caddy-module.json; \
    grep -Fq '"GoModSum": "h1:jctG0eTy0tC4ST/Q7GIPKIfxox7mhSCtcwlwF82HLVM="' /tmp/caddy-module.json; \
    go mod init teamai.invalid/caddy-build; \
    go get "$module/cmd/caddy@$version" \
        github.com/klauspost/compress@v1.20.3 \
        github.com/smallstep/certificates@v0.30.3-0.20261105213751-6d5a251fbe01 \
        golang.org/x/net@v0.62.0; \
    go mod verify; \
    mkdir /out; \
    go build -mod=readonly -trimpath -ldflags "-X $module.CustomVersion=$version" -o /out/caddy "$module/cmd/caddy"; \
    test "$(/out/caddy version)" = "$version"; \
    printf '%s\n' \
        '1dff29a640957304d9cbcd90eaf2d67d5af4718b3b65eba53147333c21864431  go.mod' \
        '2caeb5986e3df264ac33ea20a85bfcee2cdf76d5959b2663f0b3b3827d0ac7c3  go.sum' \
        | sha256sum -c -; \
    go list -m all; \
    go version -m /out/caddy > /tmp/caddy-buildinfo; \
    cat /tmp/caddy-buildinfo; \
    awk -v module="$module" -v version="$version" '\
        $1 == "mod" && $2 == module && $3 == version { caddy = 1 } \
        $1 == "dep" && $2 == "github.com/go-jose/go-jose/v3" { jose3 = 1 } \
        $1 == "dep" && $2 == "github.com/go-jose/go-jose/v4" && $3 == "v4.1.9" { jose4 = 1 } \
        $1 == "dep" && $2 == "github.com/klauspost/compress" && $3 == "v1.20.3" { compress = 1 } \
        $1 == "dep" && $2 == "github.com/smallstep/certificates" && $3 == "v0.30.3-0.20261105213751-6d5a251fbe01" { certificates = 1 } \
        $1 == "dep" && $2 == "go.step.sm/crypto" && $3 == "v0.92.0" { crypto = 1 } \
        $1 == "dep" && $2 == "golang.org/x/net" && $3 == "v0.62.0" { xnet = 1 } \
        $1 == "=>" { replaced = 1 } \
        END { \
            if (caddy && !jose3 && jose4 && compress && certificates && crypto && xnet && !replaced) exit 0; \
            print "Caddy binary dependency check failed" > "/dev/stderr"; \
            exit 1; \
        }' /tmp/caddy-buildinfo

FROM caddy:2.11.9-alpine@sha256:003a97808e781aa9f7e75cc2f43d34d461099031faf5e20faefb9f61126836f0
RUN apk upgrade --no-cache busybox busybox-binsh ssl_client libcrypto3 libssl3
COPY --from=caddy-build /out/caddy /usr/bin/caddy
COPY --from=build /app/dist /srv
COPY Caddyfile /etc/caddy/Caddyfile
RUN --network=none PUBLIC_HOST=https://teamai.example caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
