#!/bin/sh
set -eu

# The emulator-runner action invokes its script through `sh -c` and may
# consume positional arguments as shell parameters. Prefer explicit environment
# inputs there, while retaining the five-argument CLI for local use and tests.
if [ "$#" -eq 5 ]; then
  OLD_APK=$1
  CURRENT_APK=$2
  REPORT=$3
  GRADLE_FILE=$4
  AAPT=$5
elif [ "$#" -eq 0 ] && [ -n "${NEXUS_OLD_APK:-}" ] && [ -n "${NEXUS_CURRENT_APK:-}" ] && [ -n "${NEXUS_REPORT:-}" ] && [ -n "${NEXUS_GRADLE_FILE:-}" ] && [ -n "${NEXUS_AAPT:-}" ]; then
  OLD_APK=$NEXUS_OLD_APK
  CURRENT_APK=$NEXUS_CURRENT_APK
  REPORT=$NEXUS_REPORT
  GRADLE_FILE=$NEXUS_GRADLE_FILE
  AAPT=${NEXUS_AAPT:-${ANDROID_HOME:-}/build-tools/36.0.0/aapt}
else
  echo "Usage: verify-emulator-upgrade.sh OLD_APK CURRENT_APK REPORT GRADLE_FILE AAPT (or set all NEXUS_* environment inputs)" >&2
  exit 2
fi

# This script is deliberately POSIX sh: do not use Bash arrays, [[...]] or pipefail.
# CI validates this file with sh -n; local validation also passed dash -n.
# The runner invokes this file through POSIX sh. Keep the failure report even
# when adb, aapt, installation or app startup fails.
trap 'status=$?; if [ "$status" -ne 0 ]; then printf "FAIL: emulator upgrade script exited with status %s.\n" "$status" > "$REPORT"; fi' 0

test -s "$OLD_APK"
test -s "$CURRENT_APK"
test -x "$AAPT"

OLD_VERSION_CODE="$("$AAPT" dump badging "$OLD_APK" | sed -n "s/.*versionCode='\([0-9][0-9]*\)'.*/\1/p")"
test -n "$OLD_VERSION_CODE"

CURRENT_VERSION_CODE="$(sed -n 's/.*versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE_FILE")"
test -n "$CURRENT_VERSION_CODE"
test "$CURRENT_VERSION_CODE" -gt "$OLD_VERSION_CODE"

adb install "$OLD_APK"
OLD_PACKAGE_INFO="$(adb shell dumpsys package ai.wasti.nexus)"
printf '%s\n' "$OLD_PACKAGE_INFO" | grep -F "versionCode=$OLD_VERSION_CODE" >/dev/null

adb install -r "$CURRENT_APK"
CURRENT_PACKAGE_INFO="$(adb shell dumpsys package ai.wasti.nexus)"
printf '%s\n' "$CURRENT_PACKAGE_INFO" | grep -F "versionCode=$CURRENT_VERSION_CODE" >/dev/null
adb shell pm path ai.wasti.nexus

adb logcat -c
START_OUTPUT="$(adb shell am start -W -n ai.wasti.nexus/.MainActivity)"
printf '%s\n' "$START_OUTPUT"
printf '%s\n' "$START_OUTPUT" | grep -F "Status: ok" >/dev/null
sleep 10

PID="$(adb shell pidof ai.wasti.nexus)"
PID="$(printf '%s' "$PID" | tr -d '\r')"
test -n "$PID"

LOGCAT="$(adb logcat -d -t 1000 -s AndroidRuntime:E)"
if printf '%s\n' "$LOGCAT" | grep -F "FATAL EXCEPTION" >/dev/null; then
  echo "Android runtime reported a fatal exception during cold start." >&2
  exit 1
fi

printf '%s\n' "PASS: previous signed build upgraded in place; app cold-started, stayed alive for 10 seconds and emitted no fatal AndroidRuntime exception." > "$REPORT"
