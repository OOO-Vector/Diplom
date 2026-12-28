#!/usr/bin/env bash
set -euo pipefail

fetch_source() {
  local repository=$1 revision=$2
  git init -q
  git fetch --depth 1 "https://github.com/$repository.git" "$revision"
  git checkout --detach FETCH_HEAD
  test "$(git rev-parse HEAD)" = "$revision"
}

patch_modules() {
  go get golang.org/x/net@v0.64.0 "$@"
  grep -Fxq 'golang.org/x/net v0.64.0 h1:53ifrhEzp+ONK30skBCpjs0ucZyn/eIpWUhqQQjrFNM=' go.sum
  go mod verify
  sha256sum go.mod go.sum
}

build_monitor() {
  local version=$1 revision=$2 tags=$3 binary
  shift 3
  mkdir -p /out
  for binary in "$@"; do
    go build -mod=readonly -buildvcs=true -trimpath -tags "$tags" \
      -ldflags "-s -w -X github.com/prometheus/common/version.Version=$version -X github.com/prometheus/common/version.Revision=$revision" \
      -o "/out/$binary" "./cmd/$binary"
    go version -m "/out/$binary"
  done
}

"$@"
