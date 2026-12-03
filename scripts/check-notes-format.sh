#!/bin/sh
# Check the layout of one release's notes, read from stdin (the text of its CHANGELOG.md section).
# usage: check-notes-format.sh vX.Y.Z < section.md
# The section must have no intro, then up to three blocks in this order:
#   ### What's new      ### Improved      ### Bugs fixed
# Each block has text, then ends with a "**Pull requests**" line and one "- title (#N)" line per PR.
# It checks the layout only, not the wording. Exits 1 with the reason on stderr.
set -eu

TAG="${1:?usage: check-notes-format.sh vX.Y.Z < section.md}"

awk -v tag="$TAG" -v "n1=What's new" -v n2="Improved" -v n3="Bugs fixed" '
function fail(msg) { print "FAIL: " tag " notes: " msg > "/dev/stderr"; bad = 1 }
function end_block() {
  if (name == "") return
  if (text == 0) fail("\"" name "\" has no text before its pull requests")
  if (prs == 0) fail("\"" name "\" does not end with a **Pull requests** list of \"- title (#N)\" lines")
}
{ sub(/\r$/, "") }
/^### / {
  end_block()
  name = substr($0, 5); blocks++; text = 0; prs = 0; inprs = 0
  idx = (name == n1) ? 1 : (name == n2) ? 2 : (name == n3) ? 3 : 0
  if (idx == 0) fail("unknown block \"" name "\" (allowed: " n1 ", " n2 ", " n3 ")")
  else if (idx <= last) fail("\"" name "\" is out of order or repeated")
  else last = idx
  next
}
/^[ \t]*$/ { next }
name == "" { fail("text before the first ### block (no intro allowed): " $0); next }
$0 == "**Pull requests**" { if (inprs) fail("\"" name "\" has two **Pull requests** lists"); inprs = 1; next }
inprs {
  if ($0 ~ /^- .+ \(#[0-9]+\)$/) prs++
  else fail("\"" name "\": expected \"- title (#N)\" after **Pull requests**, got: " $0)
  next
}
{ text++ }
END {
  end_block()
  if (blocks == 0) fail("no ### block found")
  exit bad
}
'
