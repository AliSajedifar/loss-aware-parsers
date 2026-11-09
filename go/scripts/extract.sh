#!/usr/bin/env bash
set -euo pipefail
if [[ "${1:-}" == --help ]]; then
  echo 'Usage: extract.sh MODULE_ROOT NEW_FACTS_DIRECTORY EXTRACTOR_SOURCE_SHA256 [CONTEXT_FLAGS...]'
  echo 'Context: -repository ID -revision LABEL [-repository-root DIR] [-roles JSON] [-cgo=true|false]'
  echo 'Relative paths resolve from the caller working directory; output must be new and outside the repository.'
  exit 0
fi
if [[ $# -lt 3 ]]; then echo 'Usage: extract.sh MODULE_ROOT NEW_FACTS_DIRECTORY EXTRACTOR_SOURCE_SHA256 [CONTEXT_FLAGS...]' >&2; exit 2; fi
module_root="$(realpath -- "$1")"
output_dir="$(realpath -m -- "$2")"
producer="$3"
shift 3
# Resolve path-valued context flags before changing to the parser's module.
context=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    -repository-root|-roles)
      [[ $# -ge 2 ]] || { echo "Missing path after $1" >&2; exit 2; }
      context+=("$1" "$(realpath -- "$2")"); shift 2 ;;
    -repository-root=*|-roles=*)
      context+=("${1%%=*}=$(realpath -- "${1#*=}")"); shift ;;
    *) context+=("$1"); shift ;;
  esac
done
source "$(dirname -- "${BASH_SOURCE[0]}")/go-env.sh"
cd -- "$project_root/extractor"
# Preparation authenticates downloads. This stage never accesses a proxy.
export GOPROXY=off GOSUMDB=off
exec go run -mod=readonly ./cmd/go-extract -root "$module_root" -out "$output_dir" -producer "$producer" "${context[@]}"
