#!/bin/bash
# Signs the j3.app inside a .sit with a Developer ID certificate, under the hardened runtime, and packs it again.
# Usage: sign-app.sh <file.sit> <signing identity> <keychain>
# Native libraries inside .jar files are signed too, because notarization looks inside them.
set -euo pipefail

sit="$1"
identity="$2"
keychain="$3"
here="$(cd "$(dirname "$0")" && pwd)"
entitlements="$here/entitlements.plist"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

ditto -x -k "$sit" "$work/unpacked"
app="$(find "$work/unpacked" -maxdepth 1 -name '*.app' -type d | head -1)"
test -n "$app"

sign() {
  # $1: path; executables get the entitlements, libraries do not need them.
  if [ -x "$1" ] && [ ! -d "$1" ] && [[ "$1" != *.dylib ]] && [[ "$1" != *.jnilib ]] && [[ "$1" != *.so ]]; then
    codesign --force --timestamp --options runtime --keychain "$keychain" --sign "$identity" --entitlements "$entitlements" "$1"
  else
    codesign --force --timestamp --options runtime --keychain "$keychain" --sign "$identity" "$1"
  fi
}

is_macho() { file -b "$1" | grep -q 'Mach-O'; }

# 1. Native libraries inside jars: take each one out, sign it, put it back.
while IFS= read -r -d '' jar; do
  entries="$(zipinfo -1 "$jar" 2>/dev/null | grep -E '\.(dylib|jnilib)$' || true)"
  [ -z "$entries" ] && continue
  tmp="$work/jar"
  rm -rf "$tmp"; mkdir -p "$tmp"
  while IFS= read -r entry; do
    (cd "$tmp" && unzip -q "$jar" "$entry")
    if is_macho "$tmp/$entry"; then
      sign "$tmp/$entry"
      (cd "$tmp" && zip -q "$jar" "$entry")
    fi
  done <<< "$entries"
done < <(find "$app" -name '*.jar' -print0)

# 2. Every Mach-O file outside jars, deepest first, so an outer signature covers signed contents.
find "$app" -type f -print0 | while IFS= read -r -d '' f; do
  if is_macho "$f"; then printf '%s\t%s\0' "$(awk -F/ '{print NF}' <<< "$f")" "$f"; fi
done | sort -z -t$'\t' -k1,1nr | while IFS=$'\t' read -r -d '' _ f; do sign "$f"; done

# 3. Nested bundles (the Java runtime), then the app itself.
find "$app/Contents" -depth -type d \( -name '*.jdk' -o -name '*.bundle' -o -name '*.framework' -o -name '*.app' \) -print0 |
  while IFS= read -r -d '' b; do sign "$b"; done
codesign --force --timestamp --options runtime --keychain "$keychain" --sign "$identity" --entitlements "$entitlements" "$app"
codesign --verify --deep --strict --verbose=2 "$app"

rm -f "$sit"
ditto -c -k --keepParent "$app" "$sit"
