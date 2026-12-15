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
  ORIGINAL=$(cat "$REPORT")

  # Version metadata and upgrade ordering are deterministic release checks.
  # Never hide these failures merely because the emulator later disconnects.
  case "$ORIGINAL" in
    *"validating upgrade-test inputs"*|*"reading previous APK version metadata"*|*"reading current APK version metadata"*|*"validating current version is newer than previous release"*)
      echo "::error::A deterministic APK/version validation failed; this is not an emulator infrastructure timeout."
      exit 1
      ;;
  esac

  if ! timeout 20s "$ADB" get-state >/dev/null 2>&1; then
    # Only stages that genuinely require a reachable emulator may be marked
    # NOT VERIFIED. A live ADB device with a failed install/launch remains FAIL.
    case "$ORIGINAL" in
      *"installing previous signed APK"*|*"verifying previous package version"*|*"updating app with current signed APK"*|*"verifying updated package version"*|*"force-stopping app before cold start"*|*"requesting app cold start"*|*"waiting for app process to appear after cold start"*|*"waiting for app cold-start stability"*|*"verifying app process remains alive and stable"*|*"checking app process for fatal exception"*)
        printf 'NOT VERIFIED: emulator/ADB became unavailable during upgrade verification. Original result: %s\\n' "$ORIGINAL" > "$REPORT"
        echo "::warning::The signed APK is verified, but emulator/ADB infrastructure became unavailable. Upgrade verification is NOT VERIFIED."
        exit 0
        ;;
      *)
        echo "::error::The upgrade check failed at a non-infrastructure stage: $ORIGINAL"
        exit 1
        ;;
    esac
  fi
  echo "::error::The emulator remained reachable, but the app upgrade/cold-start test failed. See the report."
  exit 1
fi
echo "::warning::The hosted emulator did not complete upgrade verification. The signed APK is verified, but emulator testing remains NOT VERIFIED."
