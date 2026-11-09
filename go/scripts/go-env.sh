#!/usr/bin/env bash
# Source from preparation and extraction; no persistent host settings are changed.
project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
export GOTOOLCHAIN=local GOWORK=off GOENV=off CGO_ENABLED=0 GOOS=linux GOARCH=amd64
if [[ -n "${GOPARSER_GOROOT:-}" ]]; then
  export GOROOT="$GOPARSER_GOROOT"
elif [[ -z "${GOROOT:-}" && -x "$project_root/.tools/go1.27.1/go/bin/go" ]]; then
  export GOROOT="$project_root/.tools/go1.27.1/go"
fi
if [[ -n "${GOROOT:-}" ]]; then
  if [[ ! -x "$GOROOT/bin/go" ]]; then
    echo "Missing Go executable: $GOROOT/bin/go. Set GOPARSER_GOROOT to an installed Go 1.27.1 linux/amd64 SDK (docs/USAGE.md)." >&2
    return 2
  fi
  export PATH="$GOROOT/bin:$PATH"
fi
export GOFLAGS= GOEXPERIMENT= GODEBUG= GOAMD64=v1
export GOPACKAGESDRIVER=off
export GOPATH="${GOPATH:-$project_root/.deps/go}"
export GOMODCACHE="${GOMODCACHE:-$GOPATH/pkg/mod}" GOCACHE="${GOCACHE:-$project_root/.deps/go-build}"
if ! command -v go >/dev/null || [[ "$(go version)" != 'go version go1.27.1 linux/amd64' ]]; then
  echo 'Requires Go 1.27.1 linux/amd64. Install that exact SDK, then set GOPARSER_GOROOT to its Linux go directory (see docs/USAGE.md). No automatic toolchain switch.' >&2
  return 2
fi
