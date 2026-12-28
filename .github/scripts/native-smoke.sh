#!/usr/bin/env bash
# Checks a built thurin binary against the real Credential Manager of a GitHub runner:
#   .github/scripts/native-smoke.sh build/native/nativeCompile/thurin
# Unit tests run on the JVM, so this is what covers the native calls inside the native image.
set -euo pipefail

bin=$1
[ -f "$bin.exe" ] && bin="$bin.exe"
export THURIN_NO_UPDATE_CHECK=1
missing=smoke-00000000-0000-4000-8000-000000000000

fail() { echo "FAILED: $*" >&2; exit 1; }

expect_exit() {
  local want=$1 got=0
  shift
  "$@" || got=$?
  [ "$got" = "$want" ] || fail "expected exit $want, got $got: $*"
}

smoke() {
  "$bin" --version
  expect_exit 2 "$bin" launch --unhide "SMOKE_TOKEN=$missing" -- git --version
  expect_exit 5 "$bin" launch -- sh -c 'exit 5'

  if [ "${RUNNER_OS:-Windows}" = Windows ]; then
    # Batch files run through cmd.exe: & must reach them as text, not start another command.
    dir=$(mktemp -d)
    printf '@echo %%*\r\n' > "$dir/echo-args.cmd"
    got=$("$bin" launch -- "$(cygpath -w "$dir/echo-args.cmd")" 'https://h/?a=1&b=2' last | tr -d '\r')
    [ "$got" = '"https://h/?a=1&b=2" last' ] || fail "batch arguments arrived as: $got"
  fi

  name=$(printf 'first' | "$bin" add smoke --stdin | tr -d '\r')
  trap '"$bin" delete "$name" --yes >/dev/null 2>&1 || true' EXIT
  [ "$("$bin" launch --unhide "SMOKE_TOKEN=$name" -- printenv SMOKE_TOKEN | tr -d '\r')" = first ] || fail "launch did not pass the secret"

  printf 'second' | "$bin" set "$name" --stdin
  [ "$("$bin" headers --header "X-Token={{$name}}" | tr -d '\r')" = '{"X-Token":"second"}' ] || fail "headers did not print the new secret"

  "$bin" delete "$name" --yes
  expect_exit 2 "$bin" launch --unhide "SMOKE_TOKEN=$name" -- git --version
  echo "Native smoke test passed."
}

if [ "${2:-}" = --smoke-only ]; then
  smoke
  exit
fi

case "${RUNNER_OS:-}" in
  macOS)
    # A throwaway keychain, so nothing depends on the state of the runner's login keychain.
    security create-keychain -p ci thurin-ci.keychain
    security list-keychains -d user -s thurin-ci.keychain
    security default-keychain -s thurin-ci.keychain
    security unlock-keychain -p ci thurin-ci.keychain
    smoke
    ;;
  Linux)
    # Without a Secret Service, thurin must refuse to run rather than fall back to a file.
    expect_exit 3 "$bin" launch --unhide "SMOKE_TOKEN=$missing" -- git --version
    sudo apt-get update -qq
    sudo apt-get install -yqq gnome-keyring libsecret-tools
    dbus-run-session -- bash -c '
      printf ci | gnome-keyring-daemon --unlock --components=secrets >/dev/null
      "$0" "$1" --smoke-only
    ' "$0" "$bin"
    ;;
  *)
    smoke
    ;;
esac
