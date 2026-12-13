FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
# An explicit process variable takes precedence over any Vite dotenv file.
RUN VITE_AUTH_MODE=production npm run build

FROM golang:1.26.11-alpine@sha256:ecb67f987aa1a57794c91d19ade7ae0209f2f0f5496aaef9e6ae85ddf92d02ab AS caddy-build
WORKDIR /src
ENV CGO_ENABLED=0 GOTOOLCHAIN=local GOWORK=off GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org GOBIN=/out
# Use the upstream module graph from caddyserver/caddy#8368, including x/net v0.62.0.
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    set -eu; \
    module=github.com/caddyserver/caddy/v2; \
    revision=31f9f0cb99491fdd1a27f82793b78d216c5b2a76; \
    version=v2.11.8-0.20261106223313-31f9f0cb9949; \
    go mod download -json "$module@$revision" > /tmp/caddy-module.json; \
    grep -Fq "\"Version\": \"$version\"" /tmp/caddy-module.json; \
    grep -Fq '"Sum": "h1:+aVMSyuY48860YZDogXrnW5wsuzSxqysERuxY6uoCl0="' /tmp/caddy-module.json; \
    grep -Fq '"GoModSum": "h1:3tQ3Zk4H8tYDVjrXCdE/JlOZBJv3P1bTAVdG2PbslYM="' /tmp/caddy-module.json; \
    (cd "$(go env GOMODCACHE)/$module@$version" && go mod download && go mod verify); \
    go install -mod=readonly -trimpath -ldflags "-X $module.CustomVersion=$version" "$module/cmd/caddy@$version"; \
    test "$(/out/caddy version)" = "$version"; \
    go version -m /out/caddy > /tmp/caddy-buildinfo; \
    cat /tmp/caddy-buildinfo; \
    awk -v version="$version" '\
        $1 == "mod" && $2 == "github.com/caddyserver/caddy/v2" && $3 == version { caddy = 1 } \
        $1 == "dep" && $2 == "github.com/go-jose/go-jose/v3" { jose3 = 1 } \
        $1 == "dep" && $2 == "github.com/go-jose/go-jose/v4" && $3 == "v4.1.9" { jose4 = 1 } \
        $1 == "dep" && $2 == "github.com/klauspost/compress" && $3 == "v1.20.3" { compress = 1 } \
        END { exit !(caddy && !jose3 && jose4 && compress) }' /tmp/caddy-buildinfo

FROM caddy:2.11.9-alpine@sha256:003a97808e781aa9f7e75cc2f43d34d461099031faf5e20faefb9f61126836f0
RUN apk upgrade --no-cache busybox busybox-binsh ssl_client libcrypto3 libssl3
COPY --from=caddy-build /out/caddy /usr/bin/caddy
COPY --from=build /app/dist /srv
COPY Caddyfile /etc/caddy/Caddyfile
