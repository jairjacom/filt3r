#!/bin/sh
# Print the extra `gh release create` flag for a release tag.
# A tag with a hyphen after the version (v1.0.0-rc.1) is a release candidate: print --prerelease, so GitHub
# never shows it as the latest release and Obtainium does not offer it as an update to stable installs.
# A plain vX.Y.Z prints nothing.
set -eu

TAG="${1:?usage: release-flags.sh vX.Y.Z[-suffix]}"
case "$TAG" in
  v[0-9]*-*) echo "--prerelease" ;;
  v[0-9]*) ;;
  *) echo "FAIL: '$TAG' is not a release tag (expected vX.Y.Z or vX.Y.Z-suffix)" >&2; exit 1 ;;
esac
