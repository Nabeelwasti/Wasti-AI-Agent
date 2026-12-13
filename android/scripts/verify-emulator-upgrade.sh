#!/bin/sh
set -eu

# The emulator-runner action invokes its script through `sh -c`; use explicit
# environment inputs in CI while preserving the five-argument local interface.
if [ "$#" -eq 5 ]; then
  OLD_APK=$1
  CURRENT_APK=$2
  REPORT=$3
  GRADLE_FILE=$4
  AAPT=$5
elif [ "$#" -eq 0 ] && [ -n "${NEXUS_OLD_APK:-}" ] && [ -n "${NEXUS_CURRENT_APK:-}" ] && [ -n "${NEXUS_REPORT:-}" ] && [ -n "${NEXUS_GRADLE_FILE:-}" ]; then
  OLD_APK=$NEXUS_OLD_APK
  CURRENT_APK=$NEXUS_CURRENT_APK
  REPORT=$NEXUS_REPORT
  GRADLE_FILE=$NEXUS_GRADLE_FILE
  AAPT=${NEXUS_AAPT:-${ANDROID_HOME:-}/build-tools/36.0.0/aapt}
else
  echo "Usage: verify-emulator-upgrade.sh OLD_APK CURRENT_APK REPORT GRADLE_FILE AAPT (or set all NEXUS_* environment inputs)" >&2
  exit 2
fi

# Large signed APKs can take several minutes to install on software-rendered TCG
# emulators. Keep the budget configurable, but reject values that are too short
# to provide meaningful verification or so long that they can exhaust the job.
INSTALL_TIMEOUT_SECONDS=${NEXUS_ADB_INSTALL_TIMEOUT_SECONDS:-900}
case "$INSTALL_TIMEOUT_SECONDS" in
  ''|*[!0-9]*) echo "NEXUS_ADB_INSTALL_TIMEOUT_SECONDS must be an integer." >&2; exit 2 ;;
esac
if [ "$INSTALL_TIMEOUT_SECONDS" -lt 300 ] || [ "$INSTALL_TIMEOUT_SECONDS" -gt 1200 ]; then
  echo "NEXUS_ADB_INSTALL_TIMEOUT_SECONDS must be between 300 and 1200 seconds." >&2
  exit 2
fi

# Preserve the exact stage that failed; a generic exit code hid the last CI fault.
STAGE="validating upgrade-test inputs"
trap 'status=$?; if [ "$status" -ne 0 ]; then printf "FAIL: %s (exit status %s).\n" "$STAGE" "$status" > "$REPORT"; fi' 0

set_stage() {
  STAGE=$1
  printf 'NEXUS_UPGRADE_STAGE: %s\n' "$STAGE"
}
set_stage "validating upgrade-test inputs"

test -s "$OLD_APK"
test -s "$CURRENT_APK"
test -x "$AAPT"

set_stage "reading previous APK version metadata"
OLD_VERSION_CODE="$("$AAPT" dump badging "$OLD_APK" | sed -n "s/.*versionCode='\([0-9][0-9]*\)'.*/\1/p")"
test -n "$OLD_VERSION_CODE"

set_stage "reading current APK version metadata"
CURRENT_VERSION_CODE="$(sed -n 's/.*versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE_FILE")"
test -n "$CURRENT_VERSION_CODE"
test "$CURRENT_VERSION_CODE" -gt "$OLD_VERSION_CODE"

install_apk() {
  label=$1
  apk=$2
  shift 2
  attempt=1
  while [ "$attempt" -le 2 ]; do
    set_stage "installing $label (attempt $attempt/2)"
    # Non-streaming install avoids a long-lived package-manager streaming pipe
    # on software-rendered, TCG-only GitHub-hosted emulators. A full signed APK
    # can exceed five minutes to transfer and scan on a TCG-only runner.
    if timeout "${INSTALL_TIMEOUT_SECONDS}s" adb install --no-streaming "$@" "$apk"; then
      return 0
    else
      install_status=$?
      if [ "$install_status" -eq 124 ]; then
        echo "Timed out installing $label after $INSTALL_TIMEOUT_SECONDS seconds; collecting emulator diagnostics." >&2
        timeout 30s adb get-state >&2 || true
        timeout 30s adb shell df -h /data >&2 || true
        return "$install_status"
      fi
      echo "adb install failed for $label with exit status $install_status." >&2
    fi
    if [ "$attempt" -lt 2 ]; then
      echo "Install attempt $attempt failed; waiting for Android package services before retry."
      timeout 60s adb wait-for-device || true
      sleep 15
      attempt=$((attempt + 1))
    else
      return 1
    fi
  done
}

set_stage "installing previous signed APK"
install_apk "previous signed APK" "$OLD_APK"
set_stage "verifying previous package version"
OLD_PACKAGE_INFO="$(timeout 90s adb shell dumpsys package ai.wasti.nexus)"
printf '%s\n' "$OLD_PACKAGE_INFO" | grep -F "versionCode=$OLD_VERSION_CODE" >/dev/null

set_stage "updating app with current signed APK"
install_apk "current signed APK" "$CURRENT_APK" -r
set_stage "verifying updated package version"
CURRENT_PACKAGE_INFO="$(timeout 90s adb shell dumpsys package ai.wasti.nexus)"
printf '%s\n' "$CURRENT_PACKAGE_INFO" | grep -F "versionCode=$CURRENT_VERSION_CODE" >/dev/null
timeout 30s adb shell pm path ai.wasti.nexus

# Clearing logcat is a diagnostic convenience, not an application-health
# requirement. Some hosted emulator images deny log-buffer clear operations
# while still allowing reads. Never fail a valid app upgrade for that reason.
set_stage "resetting emulator logcat (best effort)"
if ! timeout 30s adb logcat -c; then
  echo "WARNING: emulator denied logcat buffer reset; continuing with PID-scoped crash checks." >&2
fi

set_stage "launching app after in-place update"
START_OUTPUT="$(timeout 120s adb shell am start -W -n ai.wasti.nexus/.MainActivity)"
printf '%s\n' "$START_OUTPUT"
printf '%s\n' "$START_OUTPUT" | grep -F "Status: ok" >/dev/null

set_stage "capturing app process before stability window"
START_PID="$(timeout 30s adb shell pidof ai.wasti.nexus)"
START_PID="$(printf '%s' "$START_PID" | tr -d '\r' | awk '{print $1}')"
test -n "$START_PID"

set_stage "waiting for app cold-start stability"
sleep 10

set_stage "verifying app process remains alive and stable"
END_PID="$(timeout 30s adb shell pidof ai.wasti.nexus)"
END_PID="$(printf '%s' "$END_PID" | tr -d '\r' | awk '{print $1}')"
test -n "$END_PID"
if [ "$END_PID" != "$START_PID" ]; then
  echo "Application process changed during the 10-second cold-start window (started $START_PID, ended $END_PID)." >&2
  exit 1
fi

# Scope AndroidRuntime inspection to the app process launched above. This
# avoids unrelated emulator/system crashes and stale log entries causing
# false failures when logcat -c is unavailable.
set_stage "checking app process AndroidRuntime for fatal exceptions"
LOGCAT="$(timeout 60s adb logcat --pid="$START_PID" -d -t 1000 -s AndroidRuntime:E)"
if printf '%s\n' "$LOGCAT" | grep -F "FATAL EXCEPTION" >/dev/null; then
  echo "Android runtime reported a fatal exception in the app process during cold start." >&2
  exit 1
fi

set_stage "writing successful upgrade evidence"
printf '%s\n' "PASS: previous signed build upgraded in place; app cold-started, stayed alive for 10 seconds and emitted no fatal AndroidRuntime exception." > "$REPORT"
