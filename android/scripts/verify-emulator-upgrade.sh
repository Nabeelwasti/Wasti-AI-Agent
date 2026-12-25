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

set_stage "validating current version is newer than previous release"
if [ "$CURRENT_VERSION_CODE" -le "$OLD_VERSION_CODE" ]; then
  echo "Current versionCode $CURRENT_VERSION_CODE must be greater than previous release versionCode $OLD_VERSION_CODE for an in-place upgrade." >&2
  exit 1
fi

recover_package_manager() {
  set_stage "recovering emulator package manager after install transport failure"
  echo "Package manager transport failed; rebooting the emulator before retry." >&2
  timeout 60s adb reboot || {
    echo "Could not request emulator reboot after package-manager failure." >&2
    return 1
  }
  timeout 180s adb wait-for-device || {
    echo "Emulator did not reconnect to ADB after reboot." >&2
    return 1
  }

  boot_elapsed=0
  while [ "$boot_elapsed" -lt 180 ]; do
    boot_state="$(timeout 15s adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\\r' || true)"
    package_state="$(timeout 15s adb shell service check package 2>/dev/null || true)"
    if [ "$boot_state" = "1" ] && printf '%s' "$package_state" | grep -F "Service package: found" >/dev/null; then
      echo "Emulator rebooted; Android package manager is responsive again."
      return 0
    fi
    sleep 5
    boot_elapsed=$((boot_elapsed + 5))
  done
  echo "Android package manager did not recover within 180 seconds after emulator reboot." >&2
  timeout 30s adb logcat -d -t 1500 -s AndroidRuntime:E ActivityManager:E PackageManager:E >&2 || true
  return 1
}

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
    install_log="${TMPDIR:-/tmp}/nexus-adb-install-$.log"
    if timeout "${INSTALL_TIMEOUT_SECONDS}s" adb install --no-streaming "$@" "$apk" >"$install_log" 2>&1; then
      cat "$install_log"
      rm -f "$install_log"
      return 0
    else
      install_status=$?
      cat "$install_log" >&2
      if [ "$install_status" -eq 124 ]; then
        echo "Timed out installing $label after $INSTALL_TIMEOUT_SECONDS seconds; collecting emulator diagnostics." >&2
        timeout 30s adb get-state >&2 || true
        timeout 30s adb shell df -h /data >&2 || true
        rm -f "$install_log"
        return "$install_status"
      fi
      if grep -E "Failure calling service package: Broken pipe|Can't find service: package|cmd: Failure calling service package" "$install_log" >/dev/null; then
        rm -f "$install_log"
        if ! recover_package_manager; then
          return 1
        fi
      else
        echo "adb install failed for $label with exit status $install_status." >&2
        rm -f "$install_log"
      fi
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

# Avoid am start -W: Android wait-for-launch can time out on software-rendered
# hosted emulators while the app process is still starting. Start asynchronously,
# then observe the actual package process.
APP_START_TIMEOUT_SECONDS=${NEXUS_APP_START_TIMEOUT_SECONDS:-120}
case "$APP_START_TIMEOUT_SECONDS" in
  ''|*[!0-9]*) echo "NEXUS_APP_START_TIMEOUT_SECONDS must be an integer." >&2; exit 2 ;;
esac
if [ "$APP_START_TIMEOUT_SECONDS" -lt 30 ] || [ "$APP_START_TIMEOUT_SECONDS" -gt 240 ]; then
  echo "NEXUS_APP_START_TIMEOUT_SECONDS must be between 30 and 240 seconds." >&2
  exit 2
fi

set_stage "force-stopping app before cold start"
timeout 30s adb shell am force-stop ai.wasti.nexus

set_stage "requesting app cold start"
START_OUTPUT="$(timeout 30s adb shell am start -n ai.wasti.nexus/.MainActivity)"
printf '%s\n' "$START_OUTPUT"
if printf '%s\n' "$START_OUTPUT" | grep -E "Error:|Exception" >/dev/null; then
  echo "Android rejected the app launch request." >&2
  exit 1
fi

set_stage "waiting for app process to appear after cold start"
START_PID=""
ELAPSED=0
while [ "$ELAPSED" -lt "$APP_START_TIMEOUT_SECONDS" ]; do
  PID_OUTPUT="$(timeout 15s adb shell pidof ai.wasti.nexus 2>/dev/null || true)"
  PID_OUTPUT="$(printf '%s' "$PID_OUTPUT" | tr -d '\r' | awk '{print $1}')"
  if [ -n "$PID_OUTPUT" ]; then
    START_PID=$PID_OUTPUT
    break
  fi
  sleep 3
  ELAPSED=$((ELAPSED + 3))
done
if [ -z "$START_PID" ]; then
  echo "App process did not appear within $APP_START_TIMEOUT_SECONDS seconds. Recent Android startup diagnostics:" >&2
  timeout 60s adb logcat -d -t 3000 -s AndroidRuntime:E ActivityManager:E ActivityTaskManager:E >&2 || true
  exit 1
fi

set_stage "waiting for app cold-start stability"
sleep 15

set_stage "verifying app process remains alive and stable"
END_PID="$(timeout 30s adb shell pidof ai.wasti.nexus)"
END_PID="$(printf '%s' "$END_PID" | tr -d '\r' | awk '{print $1}')"
test -n "$END_PID"
if [ "$END_PID" != "$START_PID" ]; then
  echo "Application process changed during the 15-second cold-start window (started $START_PID, ended $END_PID)." >&2
  exit 1
fi

# Inspect the launched app process for fatal exceptions and system activity logs
# for an ANR or process death attributed to this package.
set_stage "checking app process for fatal exceptions and startup ANR"
APP_LOGCAT="$(timeout 60s adb logcat --pid="$START_PID" -d -t 2000)"
if printf '%s\n' "$APP_LOGCAT" | grep -F "FATAL EXCEPTION" >/dev/null; then
  echo "Android runtime reported a fatal exception in the app process during cold start." >&2
  exit 1
fi
SYSTEM_LOGCAT="$(timeout 60s adb logcat -d -t 3000 -s ActivityManager:E ActivityTaskManager:E)"
if printf '%s\n' "$SYSTEM_LOGCAT" | grep -E "ANR in ai\.wasti\.nexus|Process ai\.wasti\.nexus.*has died" >/dev/null; then
  echo "Android reported an ANR or process death for ai.wasti.nexus during cold start." >&2
  exit 1
fi

set_stage "writing successful upgrade evidence"
printf '%s\n' "PASS: previous signed build upgraded in place; asynchronous cold-start request accepted, app process stayed alive for 15 seconds and no fatal exception or package ANR was detected." > "$REPORT"
