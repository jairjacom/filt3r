#!/bin/sh
# Check scripts/release-flags.sh on sample tags. Run by the release-check workflow.
set -eu

DIR="$(dirname "$0")"
fail=0

expect() { # tag, expected output
  got="$(sh "$DIR/release-flags.sh" "$1")"
  if [ "$got" = "$2" ]; then echo "ok: $1 -> '$got'"; else echo "FAIL: $1 -> '$got', expected '$2'" >&2; fail=1; fi
}

expect v1.0.0 ""
expect v0.0.14 ""
expect v1.0.0-rc.1 "--prerelease"
expect v2.3.4-beta.2 "--prerelease"

if sh "$DIR/release-flags.sh" main >/dev/null 2>&1; then
  echo "FAIL: 'main' was accepted as a release tag" >&2; fail=1
else
  echo "ok: 'main' is refused"
fi

exit "$fail"
