#!/usr/bin/env bash
set -u
set -o pipefail

usage="usage: check-changelog-links.sh [CHANGELOG.md]"
if [ $# -gt 1 ]; then
  echo "$usage" >&2
  exit 2
fi
root=$(cd "$(dirname "$0")/.." && pwd)
file=${1:-$root/CHANGELOG.md}
if [ ! -f "$file" ]; then
  echo "not found: $file" >&2
  exit 2
fi

heading_re='^## \[([^]]+)\]'
link_re='^\[([^]]+)\]: (.+)$'
compare_re='^https://[^ ]+/compare/v(.+)\.\.\.v(.+)$'
unreleased_re='^https://[^ ]+/compare/v(.+)\.\.\.HEAD$'
version_re='^[0-9]+\.[0-9]+\.[0-9]+$'

versions=()
declare -A target=()
while IFS= read -r line || [ -n "$line" ]; do
  line=${line%$'\r'}
  if [[ $line =~ $heading_re ]]; then
    name=${BASH_REMATCH[1]}
    if [ "$name" != "Unreleased" ]; then
      if [[ ! $name =~ $version_re ]]; then
        echo "heading [$name] is neither Unreleased nor MAJOR.MINOR.PATCH" >&2
        exit 2
      fi
      versions+=("$name")
    fi
  elif [[ $line =~ $link_re ]]; then
    name=${BASH_REMATCH[1]}
    if [ -z "${target[$name]+x}" ]; then
      target[$name]=${BASH_REMATCH[2]}
    fi
  fi
done < "$file"

n=${#versions[@]}
if [ "$n" -eq 0 ]; then
  echo "no version heading found" >&2
  exit 2
fi
newest=${versions[0]}

findings=()
for ((i = 0; i < n; i++)); do
  v=${versions[i]}
  if [ -z "${target[$v]+x}" ]; then
    findings+=("heading [$v] has no link line")
    continue
  fi
  t=${target[$v]}
  if [[ $t =~ $compare_re ]]; then
    from=${BASH_REMATCH[1]}
    to=${BASH_REMATCH[2]}
    if [ "$to" != "$v" ]; then
      findings+=("link [$v] ends at v$to, not v$v")
    fi
    if [ $((i + 1)) -lt "$n" ] && [ "$from" != "${versions[i + 1]}" ]; then
      findings+=("link [$v] starts at v$from, not at v${versions[i + 1]}, the next older heading")
    fi
  else
    findings+=("link [$v] is not <url>/compare/v<from>...v$v: $t")
  fi
done

if [ -z "${target[Unreleased]+x}" ]; then
  findings+=("no [Unreleased] link line")
else
  t=${target[Unreleased]}
  if ! [[ $t =~ $unreleased_re ]] || [ "${BASH_REMATCH[1]}" != "$newest" ]; then
    findings+=("[Unreleased] must be <url>/compare/v$newest...HEAD, found: $t")
  fi
fi

if [ "${#findings[@]}" -gt 0 ]; then
  for f in "${findings[@]}"; do
    echo "::error::$file: $f" >&2
  done
  exit 1
fi
echo "ok: $n version headings, newest $newest"
