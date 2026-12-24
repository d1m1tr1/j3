#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
identity='Private signing identity (FAKE)'
KEYCHAIN='fake keychain'
codesign() {
  [[ "$*" == "--force --timestamp --keychain $KEYCHAIN --sign $identity j3-aarch64.dmg" ]] || exit 9
  echo call >> "$tmp/log"
  echo "$identity" >&2
  case "$mode" in
    recover) if [[ $(wc -l < "$tmp/log") -ge 3 ]]; then return 0; fi ;;
    other) echo "invalid certificate" >&2; return 6 ;;
  esac
  echo 'The timestamp service is not available.' >&2
  return 5
}
sleep() { echo "wait $1" >> "$tmp/log"; }
check() {
  mode=$1
  : > "$tmp/log"
  status=0
  (source ./j3-sign-dmg.sh) > "$tmp/output" 2>&1 || status=$?
  [[ $status == "$2" && $(cat "$tmp/log") == "$3" && $(cat "$tmp/output") != *"$identity"* ]]
}
check recover 0 $'call\nwait 5\ncall'
check other 6 'call'
check exhaust 5 $'call\nwait 5\ncall\nwait 15\ncall\nwait 30\ncall\nwait 60\ncall\nwait 120\ncall'
echo '3 disk image signing tests passed'
