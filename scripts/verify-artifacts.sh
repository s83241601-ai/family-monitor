#!/usr/bin/env bash
# Verify built APKs and refresh SHA-256 checksums in artifacts/.
# Usage: scripts/verify-artifacts.sh
set -euo pipefail
cd "$(dirname "$0")/.."

fail=0
for apk in artifacts/family-monitor-companion-debug.apk artifacts/family-monitor-admin-debug.apk; do
  if [ ! -s "$apk" ]; then
    echo "MISSING: $apk"
    fail=1
    continue
  fi
  echo "== $apk =="
  unzip -tqq "$apk"
  ls -lh "$apk"
  if [ -n "${ANDROID_HOME:-}" ]; then
    BT="$(find "$ANDROID_HOME/build-tools" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -1 || true)"
    if [ -n "$BT" ] && [ -x "$BT/aapt" ]; then
      "$BT/aapt" dump badging "$apk" | grep -E "^package:|^sdkVersion:|^targetSdkVersion:|^launchable-activity:"
    fi
    if [ -n "$BT" ] && [ -x "$BT/apksigner" ]; then
      "$BT/apksigner" verify --verbose "$apk" | grep -E "^Verifies|Verified using v2"
    fi
  fi
done

shopt -s nullglob
apks=(artifacts/*.apk)
if [ "${#apks[@]}" -gt 0 ]; then
  sha256sum "${apks[@]}" > artifacts/SHA256SUMS.txt
  cat artifacts/SHA256SUMS.txt
fi
exit "$fail"
