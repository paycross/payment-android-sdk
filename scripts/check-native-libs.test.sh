#!/usr/bin/env bash
set -u
set -o pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/.." && pwd)
check="$here/check-native-libs.sh"
for tool in zip unzip; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "$tool is required by check-native-libs.test.sh" >&2
    exit 2
  fi
done
work=$(mktemp -d "${TMPDIR:-/tmp}/check-native-libs-XXXXXX")
trap 'rm -rf "$work"' EXIT
failures=0
stage_no=0
out=""
err=""
code=0

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

mkarchive() {
  local out_path=$1
  shift
  local stage="$work/stage-$stage_no"
  stage_no=$((stage_no + 1))
  mkdir -p "$stage" "$(dirname "$out_path")"
  local member
  for member in "$@"; do
    mkdir -p "$stage/$(dirname "$member")"
    : > "$stage/$member"
  done
  (cd "$stage" && find . -type f | sed 's|^\./||' | zip -q -@ "$out_path")
}

check_run() {
  local allow=$1
  shift
  out=$(env NATIVE_LIBS_ALLOWLIST="$allow" bash "$check" "$@" 2>"$work/stderr" </dev/null)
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

empty_allow="$work/empty-allow.txt"
printf '# no native libraries are allowed\n' > "$empty_allow"
verified_line='# 16 KB verified by Test Person on 2026-12-15'
no_line='has no "# 16 KB verified by <who> on <YYYY-MM-DD>" line above it'

while IFS='|' read -r archive member; do
  mkarchive "$work/planted/$archive" "$member" AndroidManifest.xml classes.jar
  check_run "$empty_allow" "$work/planted/$archive"
  expect "planted $member in $archive" 1 "" "$archive contains $member"
  if grep -qF "ok:" <<<"$out"; then
    fail "planted $member in $archive: printed ok"
  fi
done <<'EOF'
lib-1.0.aar|jni/arm64-v8a/libplanted.so
jna-5.0.jar|com/sun/jna/android-aarch64/libjnidispatch.so
hidden-2.0.aar|assets/libhidden.so
EOF

mkarchive "$work/mix/clean-1.0.aar" AndroidManifest.xml classes.jar
mkarchive "$work/mix/dirty-1.0.aar" jni/x86_64/libdirty.so
check_run "$empty_allow" "$work/mix/clean-1.0.aar" "$work/mix/dirty-1.0.aar"
expect "one dirty archive among clean ones" 1 "" "dirty-1.0.aar contains jni/x86_64/libdirty.so"
if grep -qF "clean-1.0.aar" <<<"$err"; then
  fail "one dirty archive among clean ones: the clean archive is named"
fi

mkarchive "$work/clean/ok-1.0.aar" AndroidManifest.xml classes.jar assets/libnot.so.txt META-INF/also.sock res/raw/so assets/solo
mkarchive "$work/clean/plain-1.0.jar" com/example/A.class META-INF/MANIFEST.MF
check_run "$empty_allow" "$work/clean/ok-1.0.aar" "$work/clean/plain-1.0.jar"
expect "archives without native libraries" 0 "ok: 2 archives, no unlisted native libraries" ""
if [ -n "$err" ]; then
  fail "archives without native libraries: stderr is not empty: $err"
fi

mkarchive "$work/allow/lib-1.0.aar" jni/arm64-v8a/libplanted.so classes.jar
entry='lib-1.0.aar:jni/arm64-v8a/libplanted.so'

printf '%s\n' "$verified_line" "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "an entry with its verification line" 0 "allowed: $entry" ""

printf '%s\n' "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "an entry without a verification line" 2 "" "$no_line"

printf '%s\n' "$verified_line" "" "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "a verification line separated by a blank line" 2 "" "$no_line"

printf '%s\n' "$verified_line" "# another comment" "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "a verification line followed by another comment" 2 "" "$no_line"

printf '%s\n' "# verified by Test Person" "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "a verification line in another wording" 2 "" "$no_line"

printf '%s\n' "# 16 KB verified by Test Person on yesterday" "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "a verification line without a date" 2 "" "$no_line"

while IFS= read -r wrong; do
  printf '%s\n' "$verified_line" "$wrong" > "$work/allow.txt"
  check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
  expect "entry $wrong does not cover $entry" 1 "" "lib-1.0.aar contains jni/arm64-v8a/libplanted.so"
done <<'EOF'
lib-1.1.aar:jni/arm64-v8a/libplanted.so
other-1.0.aar:jni/arm64-v8a/libplanted.so
lib-1.0.aar:jni/x86_64/libplanted.so
lib-1.0.aar:libplanted.so
EOF

printf '%s\n' "$verified_line" "x$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "an entry that holds the key as a substring" 1 "" "lib-1.0.aar contains jni/arm64-v8a/libplanted.so"

printf '%s\n' "$verified_line " "$entry" > "$work/allow.txt"
check_run "$work/allow.txt" "$work/allow/lib-1.0.aar"
expect "a verification line with a trailing space" 0 "allowed: $entry" ""

printf '%s\n' "$verified_line" "lib-1.0.aar:jni/arm64-v8a/libplanted" > "$work/malformed.txt"
check_run "$work/malformed.txt" "$work/missing-1.0.aar"
expect "a malformed allowlist line stops the check before an archive is opened" 2 "" "$work/malformed.txt line 2: not <artifact>:<entry>.so"
if grep -qF "not found:" <<<"$err"; then
  fail "a malformed allowlist line stops the check before an archive is opened: an archive was opened"
fi

mkarchive "$work/dir/outputs/aar/sdk-release.aar" jni/arm64-v8a/libplanted.so classes.jar
check_run "$empty_allow" "$work/dir"
expect "a planted library under a directory argument" 1 "" "sdk-release.aar contains jni/arm64-v8a/libplanted.so"
mkdir -p "$work/emptydir/sub"
check_run "$empty_allow" "$work/emptydir"
expect "a directory without archives" 2 "" "no .aar or .jar under $work/emptydir"

printf 'not a zip\n' > "$work/bad-1.0.aar"
check_run "$empty_allow" "$work/bad-1.0.aar"
expect "a file that is not a zip archive" 2 "" "cannot read $work/bad-1.0.aar as a zip archive"
check_run "$empty_allow" "$work/missing-1.0.aar"
expect "a path that does not exist" 2 "" "not found: $work/missing-1.0.aar"
check_run "$empty_allow"
expect "no arguments" 2 "" "usage: check-native-libs.sh"

check_run "$empty_allow" --min-archives 3 "$work/clean/ok-1.0.aar" "$work/clean/plain-1.0.jar"
expect "fewer archives than --min-archives" 2 "" "scanned 2 archives, expected at least 3"
check_run "$empty_allow" --min-archives 2 "$work/clean/ok-1.0.aar" "$work/clean/plain-1.0.jar"
expect "as many archives as --min-archives" 0 "ok: 2 archives" ""
check_run "$empty_allow" --min-archives many "$work/clean/ok-1.0.aar"
expect "a --min-archives that is not a number" 2 "" "usage: check-native-libs.sh"

committed="$repo/sdk/native-libs-allowlist.txt"
stage="$work/committed-stage"
count=0
mkdir -p "$stage" "$work/committed"
while IFS= read -r line; do
  case "$line" in
    ''|'#'*) continue ;;
  esac
  artifact=${line%%:*}
  member=${line#*:}
  mkdir -p "$stage/$artifact/$(dirname "$member")"
  : > "$stage/$artifact/$member"
  count=$((count + 1))
done < "$committed"
mkarchive "$work/committed/clean-1.0.aar" AndroidManifest.xml
for dir in "$stage"/*/; do
  [ -d "$dir" ] || continue
  artifact=$(basename "$dir")
  (cd "$dir" && find . -type f | sed 's|^\./||' | zip -q -@ "$work/committed/$artifact")
done
check_run "$committed" "$work/committed"
expect "the committed allowlist" 0 "ok: " ""
got=$(grep -c '^allowed: ' <<<"$out")
if [ "$got" -ne "$count" ]; then
  fail "the committed allowlist: $got of $count entries were allowed"
fi

if [ "$failures" -gt 0 ]; then
  echo "$failures check(s) failed" >&2
  exit 1
fi
echo "ok"
exit 0
