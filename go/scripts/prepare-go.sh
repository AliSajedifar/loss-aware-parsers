#!/usr/bin/env bash
set -euo pipefail
if [[ "${1:-}" == --help ]]; then
  echo 'Usage: prepare-go.sh [MODULE_ROOT [0|1]] (default: parser module, cgo=0; online, locked build dependencies only)'
  exit 0
fi
if [[ $# -gt 2 ]]; then echo 'Usage: prepare-go.sh [MODULE_ROOT [0|1]]' >&2; exit 2; fi
source "$(dirname -- "${BASH_SOURCE[0]}")/go-env.sh"
module_root="$(realpath -- "${1:-$project_root/extractor}")"
[[ -f "$module_root/go.mod" ]] || { echo "Missing go.mod in module root: $module_root" >&2; exit 2; }
export CGO_ENABLED="${2:-0}"
[[ "$CGO_ENABLED" == 0 || "$CGO_ENABLED" == 1 ]] || { echo 'cgo must be 0 or 1' >&2; exit 2; }
export GOPROXY=https://proxy.golang.org GOSUMDB=sum.golang.org
cd -- "$module_root"
# Download only the committed active build graph; do not tidy, upgrade or test.
# Unlike -e, an ordinary list fails if dependencies or checksums are missing.
go list -deps -mod=readonly -buildvcs=false ./... >/dev/null
echo "Prepared locked build dependencies: $module_root (cgo=$CGO_ENABLED)"
