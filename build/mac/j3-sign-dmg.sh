#!/bin/bash
# The release step supplies the temporary keychain and signing identity.
set -euo pipefail
: "${identity:?Missing signing identity}" "${KEYCHAIN:?Missing keychain}"
for delay in 5 15 30 60 120 0; do
  if output=$(codesign --force --timestamp --keychain "$KEYCHAIN" --sign "$identity" j3-aarch64.dmg 2>&1); then
    exit 0
  else
    status=$?
  fi
  # Keep codesign output private. It can include the certificate name.
  if [[ "$output" != *"The timestamp service is not available"* || $delay == 0 ]]; then
    echo "Disk image signing failed (exit $status)." >&2
    exit "$status"
  fi
  echo "Timestamp service unavailable. Retrying in $delay seconds." >&2
  sleep "$delay" || exit 1
done
