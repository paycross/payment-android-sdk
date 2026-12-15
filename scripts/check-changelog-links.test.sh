#!/usr/bin/env bash
set -u
set -o pipefail

here=$(cd "$(dirname "$0")" && pwd)
check="$here/check-changelog-links.sh"
repo_changelog="$here/../CHANGELOG.md"
work=$(mktemp -d "${TMPDIR:-/tmp}/check-changelog-links-XXXXXX")
trap 'rm -rf "$work"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
failures=0
out=""
err=""
code=0

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

base() {
  cat <<'EOF'
# Changelog

## [Unreleased]

## [0.9.0] - 2026-12-15

### Added

- x

## [0.8.7] - 2026-12-15

## [0.8.5] - 2026-09-10

[Unreleased]: https://github.com/paycross/payment-android-sdk/compare/v0.9.0...HEAD
[0.9.0]: https://github.com/paycross/payment-android-sdk/compare/v0.8.7...v0.9.0
[0.8.7]: https://github.com/paycross/payment-android-sdk/compare/v0.8.5...v0.8.7
[0.8.5]: https://github.com/paycross/payment-android-sdk/compare/v0.8.4...v0.8.5
EOF
}

run_check() {
  out=$(bash "$check" "$@" 2>"$work/stderr" </dev/null)
  code=$?
  err=$(cat "$work/stderr")
}

expect() {
  local name=$1 want_code=$2 want_out=$3 want_err=$4
  if [ "$code" -ne "$want_code" ]; then
    fail "$name: exit $code, want $want_code; stderr: $err"
    return
  fi
  if [ -n "$want_out" ] && ! grep -qF -- "$want_out" <<<"$out"; then
    fail "$name: stdout lacks: $want_out"
  fi
  if [ -n "$want_err" ] && ! grep -qF -- "$want_err" <<<"$err"; then
    fail "$name: stderr lacks: $want_err"
  fi
}

run_check
expect "the repository CHANGELOG passes the link check" 0 "ok: " ""
if [ -n "$err" ]; then
  fail "the repository CHANGELOG passes the link check: stderr is not empty: $err"
fi
newest=$(grep -m1 -E '^## \[[0-9]+\.[0-9]+\.[0-9]+\]' "$repo_changelog" | sed -E 's/^## \[([0-9]+\.[0-9]+\.[0-9]+)\].*/\1/')
if ! grep -qF " version headings, newest $newest" <<<"$out"; then
  fail "the repository CHANGELOG passes the link check: stdout lacks newest $newest: $out"
fi

base > "$work/base.md"
sed 's/$/\r/' "$work/base.md" > "$work/base-crlf.md"
for file in "$work/base.md" "$work/base-crlf.md"; do
  run_check "$file"
  expect "a consistent CHANGELOG passes: $(basename "$file")" 0 "ok: 3 version headings, newest 0.9.0" ""
  if [ -n "$err" ]; then
    fail "a consistent CHANGELOG passes: $(basename "$file"): stderr is not empty: $err"
  fi
done

for removed in "0.9.0" "0.8.7" "0.8.5" "0.9.0 0.8.5"; do
  args=()
  for v in $removed; do
    args+=(-e "[$v]: ")
  done
  name=${removed// /_}
  base | grep -vF "${args[@]}" > "$work/no-link-$name.md"
  run_check "$work/no-link-$name.md"
  expect "a heading without a link line: $removed" 1 "" ""
  for v in 0.9.0 0.8.7 0.8.5; do
    case " $removed " in
      *" $v "*)
        if ! grep -qF "heading [$v] has no link line" <<<"$err"; then
          fail "a heading without a link line: $removed: stderr lacks: heading [$v] has no link line"
        fi
        ;;
      *)
        if grep -qF "heading [$v] has no link line" <<<"$err"; then
          fail "a heading without a link line: $removed: stderr names kept heading $v"
        fi
        ;;
    esac
  done
  if grep -qF "ok:" <<<"$out"; then
    fail "a heading without a link line: $removed: stdout has ok:"
  fi
done

base | sed 's|^\[Unreleased\]: .*|[Unreleased]: https://github.com/paycross/payment-android-sdk/compare/v0.8.7...HEAD|' > "$work/unreleased-old.md"
base | sed 's|^\[Unreleased\]: .*|[Unreleased]: https://github.com/paycross/payment-android-sdk/compare/v0.9.0...main|' > "$work/unreleased-main.md"
base | grep -vF "[Unreleased]: " > "$work/unreleased-none.md"
run_check "$work/unreleased-old.md"
expect "Unreleased at an old tag" 1 "" "[Unreleased] must be <url>/compare/v0.9.0...HEAD, found: https://github.com/paycross/payment-android-sdk/compare/v0.8.7...HEAD"
run_check "$work/unreleased-main.md"
expect "Unreleased on a branch name" 1 "" "[Unreleased] must be <url>/compare/v0.9.0...HEAD, found: https://github.com/paycross/payment-android-sdk/compare/v0.9.0...main"
run_check "$work/unreleased-none.md"
expect "Unreleased without a link line" 1 "" "no [Unreleased] link line"

base | sed 's|^\[0\.9\.0\]: .*|[0.9.0]: https://github.com/paycross/payment-android-sdk/compare/v0.8.7...v0.8.8|' > "$work/to-wrong.md"
base | sed 's|^\[0\.9\.0\]: .*|[0.9.0]: https://github.com/paycross/payment-android-sdk/compare/v0.8.5...v0.9.0|' > "$work/from-skips.md"
base | sed 's|^\[0\.9\.0\]: .*|[0.9.0]: https://github.com/paycross/payment-android-sdk/releases/tag/v0.9.0|' > "$work/not-compare.md"
run_check "$work/to-wrong.md"
expect "a compare link that ends at another version" 1 "" "link [0.9.0] ends at v0.8.8, not v0.9.0"
run_check "$work/from-skips.md"
expect "a compare link that skips a heading" 1 "" "link [0.9.0] starts at v0.8.5, not at v0.8.7, the next older heading"
run_check "$work/not-compare.md"
expect "a link that is not a compare link" 1 "" "link [0.9.0] is not <url>/compare/v<from>...v0.9.0: https://github.com/paycross/payment-android-sdk/releases/tag/v0.9.0"

run_check "$work/base.md" "$work/base.md"
expect "two arguments are refused" 2 "" "usage: check-changelog-links.sh [CHANGELOG.md]"
if [ -n "$out" ]; then
  fail "two arguments are refused: stdout is not empty: $out"
fi
run_check "$work/none.md"
expect "a missing file is refused" 2 "" "not found: $work/none.md"
if [ -n "$out" ]; then
  fail "a missing file is refused: stdout is not empty: $out"
fi
{ base; echo '## [0.9] - 2026-12-15'; } > "$work/bad-heading.md"
run_check "$work/bad-heading.md"
expect "a heading that is neither Unreleased nor a version is refused" 2 "" "heading [0.9] is neither Unreleased nor MAJOR.MINOR.PATCH"
if [ -n "$out" ]; then
  fail "a heading that is neither Unreleased nor a version is refused: stdout is not empty: $out"
fi
printf '# Changelog\n\nThe intro only.\n' > "$work/intro.md"
run_check "$work/intro.md"
expect "a file with no version heading is refused" 2 "" "no version heading found"
if [ -n "$out" ]; then
  fail "a file with no version heading is refused: stdout is not empty: $out"
fi

if [ "$failures" -gt 0 ]; then
  echo "$failures check(s) failed" >&2
  exit 1
fi
echo ok
