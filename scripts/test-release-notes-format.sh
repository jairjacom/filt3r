#!/bin/sh
# Check the release notes layout rules (scripts/check-notes-format.sh through scripts/release-notes.sh) on sample
# changelogs. Run by the release-check workflow.
set -eu

DIR="$(dirname "$0")"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
fail=0

# expect ok|bad, tag, name; the changelog text comes from stdin.
expect() {
  cat > "$WORK/CHANGELOG.md"
  if sh "$DIR/release-notes.sh" "$2" "$WORK/CHANGELOG.md" > /dev/null 2> "$WORK/err"; then got=ok; else got=bad; fi
  if [ "$got" = "$1" ]; then echo "ok: $3 -> $got"; else echo "FAIL: $3 -> $got, expected $1" >&2; cat "$WORK/err" >&2; fail=1; fi
}

expect ok v1.0.0 "all three blocks" <<'EOF'
# Changelog

## v1.0.0

### What's new

**Firewall**: block any app on Wi-Fi, on mobile data or while the phone is locked.

**Pull requests**
- Add the firewall (#12)
- Add the firewall screen (#13)

### Improved

Stronger protection against broken servers.

**Pull requests**
- Harden downloads (#14)

### Bugs fixed

The app no longer closes when you press Stop.

**Pull requests**
- Fix Stop crash (#15)

## v0.0.14

- old flat entry
EOF

expect ok v1.0.0-rc.2 "one block only" <<'EOF'
## v1.0.0-rc.2

### Bugs fixed

Restart works again.

**Pull requests**
- Fix restart (#20)
EOF

expect bad v1.0.0 "intro before the first block" <<'EOF'
## v1.0.0

Welcome to the stable release.

### Improved

Faster.

**Pull requests**
- Speed up (#1)
EOF

expect bad v1.0.0 "blocks out of order" <<'EOF'
## v1.0.0

### Bugs fixed

A fix.

**Pull requests**
- Fix (#1)

### Improved

Faster.

**Pull requests**
- Speed up (#2)
EOF

expect bad v1.0.0 "unknown block name" <<'EOF'
## v1.0.0

### Security

Safer.

**Pull requests**
- Harden (#1)
EOF

expect bad v1.0.0 "block with no text" <<'EOF'
## v1.0.0

### Improved

**Pull requests**
- Speed up (#1)
EOF

expect bad v1.0.0 "block with no pull request list" <<'EOF'
## v1.0.0

### Improved

Faster.
EOF

expect bad v1.0.0 "pull request list with no entries" <<'EOF'
## v1.0.0

### Improved

Faster.

**Pull requests**
EOF

expect bad v1.0.0 "pull request line without a number" <<'EOF'
## v1.0.0

### Improved

Faster.

**Pull requests**
- Speed up
EOF

expect bad v1.0.0 "text after the pull request list" <<'EOF'
## v1.0.0

### Improved

Faster.

**Pull requests**
- Speed up (#1)

Full Changelog: v0.0.14...v1.0.0
EOF

expect bad v1.0.0 "old flat bullets" <<'EOF'
## v1.0.0

- Added a firewall.
EOF

expect bad v1.0.0-rc.3 "flat bullets on a later rc" <<'EOF'
## v1.0.0-rc.3

- Added a firewall.
EOF

expect ok v1.0.0-rc.1 "rc.1 stays exempt" <<'EOF'
## v1.0.0-rc.1

- Added a firewall.
EOF

expect ok v0.0.14 "older release stays exempt" <<'EOF'
## v0.0.14

- Added sharing.
EOF

exit "$fail"
