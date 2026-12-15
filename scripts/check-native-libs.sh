#!/usr/bin/env bash
set -u
set -o pipefail

usage="usage: check-native-libs.sh [--min-archives N] <aar-jar-or-dir>..."
min=1
if [ "${1:-}" = "--min-archives" ]; then
  if [ $# -lt 2 ] || ! [[ "$2" =~ ^[0-9]+$ ]]; then
    echo "$usage" >&2
    exit 2
  fi
  min=$2
  shift 2
fi
if [ $# -eq 0 ]; then
  echo "$usage" >&2
  exit 2
fi
if ! command -v unzip >/dev/null 2>&1; then
  echo "::error::unzip is required by check-native-libs.sh" >&2
  exit 2
fi

root=$(cd "$(dirname "$0")/.." && pwd)
allowlist=${NATIVE_LIBS_ALLOWLIST:-$root/sdk/native-libs-allowlist.txt}
if [ ! -f "$allowlist" ]; then
  echo "::error::allowlist not found: $allowlist" >&2
  exit 2
fi

verified_re='^# 16 KB verified by .+ on [0-9]{4}-[0-9]{2}-[0-9]{2}$'
entry_re='^[^:[:space:]]+:[^:[:space:]]+\.so$'
verified=0
lineno=0
bad=0
allowed_list=""
while IFS= read -r line || [ -n "$line" ]; do
  lineno=$((lineno + 1))
  line="${line%"${line##*[![:blank:]]}"}"
  if [[ "$line" =~ $verified_re ]]; then
    verified=1
  elif [[ "$line" == "#"* ]] || [[ -z "${line//[[:space:]]/}" ]]; then
    verified=0
  elif [[ "$line" =~ $entry_re ]]; then
    if [ "$verified" -eq 0 ]; then
      echo "::error::$allowlist line $lineno: $line has no \"# 16 KB verified by <who> on <YYYY-MM-DD>\" line above it" >&2
      bad=1
    else
      allowed_list+="$line"$'\n'
    fi
  else
    echo "::error::$allowlist line $lineno: not <artifact>:<entry>.so: $line" >&2
    bad=1
  fi
done < "$allowlist"
if [ "$bad" -ne 0 ]; then
  exit 2
fi

archives=()
for arg in "$@"; do
  if [ -d "$arg" ]; then
    found=0
    while IFS= read -r file; do
      archives+=("$file")
      found=1
    done < <(find "$arg" -type f \( -name '*.aar' -o -name '*.jar' \) | LC_ALL=C sort)
    if [ "$found" -eq 0 ]; then
      echo "::error::no .aar or .jar under $arg" >&2
      exit 2
    fi
  elif [ -f "$arg" ]; then
    archives+=("$arg")
  else
    echo "::error::not found: $arg" >&2
    exit 2
  fi
done
if [ "${#archives[@]}" -lt "$min" ]; then
  echo "::error::scanned ${#archives[@]} archives, expected at least $min" >&2
  exit 2
fi

violations=0
for archive in "${archives[@]}"; do
  name=$(basename "$archive")
  if ! entries=$(unzip -Z1 "$archive" 2>/dev/null); then
    echo "::error::cannot read $archive as a zip archive" >&2
    exit 2
  fi
  while IFS= read -r entry; do
    case "$entry" in
      *.so) ;;
      *) continue ;;
    esac
    key="$name:$entry"
    if grep -qxF -- "$key" <<<"$allowed_list"; then
      echo "allowed: $key"
    else
      echo "::error::$name contains $entry, a native library whose 16 KB page alignment is not verified; verify it, then list \"$key\" in sdk/native-libs-allowlist.txt under a \"# 16 KB verified by <who> on <YYYY-MM-DD>\" line" >&2
      violations=$((violations + 1))
    fi
  done <<<"$entries"
done
if [ "$violations" -gt 0 ]; then
  exit 1
fi
echo "ok: ${#archives[@]} archives, no unlisted native libraries"
exit 0
