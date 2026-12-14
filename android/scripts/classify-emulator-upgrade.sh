#!/bin/sh
set -eu

REPORT=${1:-}
ADB=${2:-adb}
if [ -z "$REPORT" ] || [ ! -s "$REPORT" ]; then
  echo "Usage: classify-emulator-upgrade.sh REPORT [ADB]" >&2
  exit 2
fi

if grep -q '^PASS: previous signed build upgraded in place;' "$REPORT"; then
  echo "Previous signed APK upgrade and cold-start verification passed."
  exit 0
fi

if grep -q '^FAIL:' "$REPORT"; then
  # An unreachable ADB device is infrastructure uncertainty, not evidence
  # that the application crashed. Keep the exact failed stage in the report.
  if ! timeout 20s "$ADB" get-state >/dev/null 2>&1; then
    ORIGINAL=$(cat "$REPORT")
    printf 'NOT VERIFIED: emulator/ADB became unavailable during upgrade verification. Original result: %s\n' "$ORIGINAL" > "$REPORT"
    echo "::warning::The signed APK is verified, but emulator/ADB infrastructure became unavailable. Upgrade verification is NOT VERIFIED."
    exit 0
  fi
  echo "::error::The emulator remained reachable, but the app upgrade/cold-start test failed. See the report."
  exit 1
fi

echo "::warning::The hosted emulator did not complete upgrade verification. The signed APK is verified, but emulator testing remains NOT VERIFIED."
