#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
VERIFY="$ROOT/android/scripts/verify-emulator-upgrade.sh"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' 0 HUP INT TERM
mkdir -p "$TMP/bin" "$TMP/android-sdk/build-tools/36.0.0"
printf old > "$TMP/old.apk"
printf current > "$TMP/current.apk"
cat > "$TMP/app.gradle.kts" <<'EOF'
versionCode = 41
EOF
cat > "$TMP/android-sdk/build-tools/36.0.0/aapt" <<'EOF'
#!/bin/sh
case "$3" in
  *old.apk) printf "%s\n" "package: name='ai.wasti.nexus' versionCode='40' versionName='0.5.36'";;
  *) echo "Unexpected APK path" >&2; exit 1;;
esac
EOF
export NEXUS_TEST_TMP="$TMP"
cat > "$TMP/bin/adb" <<'EOF'
#!/bin/sh
case "$1" in
  install)
    case "$*" in
      *old.apk*) echo versionCode=40 > "$NEXUS_TEST_TMP/installed-version";;
      *current.apk*)
        if [ "${NEXUS_TEST_PACKAGE_RECOVERY:-0}" = "1" ] && [ ! -f "$NEXUS_TEST_TMP/package-manager-recovered" ]; then
          echo "cmd: Failure calling service package: Broken pipe (32)" >&2
          exit 1
        fi
        echo versionCode=41 > "$NEXUS_TEST_TMP/installed-version"
        ;;
      *) echo "Unexpected APK install path: $*" >&2; exit 1;;
    esac
    ;;
  reboot) touch "$NEXUS_TEST_TMP/package-manager-recovered";;
  wait-for-device|get-state) exit 0;;
  shell)
    case "$2:$3" in
      dumpsys:package) cat "$NEXUS_TEST_TMP/installed-version";;
      pm:path) echo "package:/data/app/ai.wasti.nexus/base.apk";;
      df:-h) echo "/data 1G 1M 999M 1% /data";;
      getprop:sys.boot_completed) echo 1;;
      service:check) echo "Service package: found";;
      am:force-stop) exit 0;;
      am:start) printf "Starting: Intent { cmp=ai.wasti.nexus/.MainActivity }\n";;
      pidof:ai.wasti.nexus) echo 1234;;
      *) echo "Unexpected adb shell command: $*" >&2; exit 1;;
    esac
    ;;
  logcat)
    case "$2" in
      -c)
        if [ "${NEXUS_TEST_LOGCAT_CLEAR_FAIL:-0}" = "1" ]; then
          echo "simulated logcat clear permission failure" >&2
          exit 1
        fi
        ;;
      --pid=*)
        if [ "${NEXUS_TEST_FATAL:-0}" = "1" ]; then
          echo "FATAL EXCEPTION: simulated app crash"
        fi
        ;;
      -d) exit 0;;
      *) echo "Unexpected adb logcat command: $*" >&2; exit 1;;
    esac
    ;;
  *) echo "Unexpected adb command: $*" >&2; exit 1;;
esac
EOF
cat > "$TMP/bin/sleep" <<'EOF'
#!/bin/sh
exit 0
EOF
cat > "$TMP/bin/timeout" <<'EOF'
#!/bin/sh
printf '%s %s\n' "$1" "$2" >> "$NEXUS_TEST_TMP/timeout-calls"
shift
if [ "${NEXUS_TEST_TIMEOUT_INSTALL:-0}" = "1" ] && [ "$1" = adb ] && [ "$2" = install ]; then
  exit 124
fi
exec "$@"
EOF
chmod +x "$TMP/android-sdk/build-tools/36.0.0/aapt" "$TMP/bin/adb" "$TMP/bin/sleep" "$TMP/bin/timeout"
export PATH="$TMP/bin:$PATH"
export ANDROID_HOME="$TMP/android-sdk"
export NEXUS_ADB_INSTALL_TIMEOUT_SECONDS=900

# Keep the original local CLI contract working.
sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/cli-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/cli-report.txt"
grep -q 'asynchronous cold-start request accepted' "$TMP/cli-report.txt"
[ "$(grep -c '^900s adb$' "$TMP/timeout-calls")" -ge 2 ]

# Exercise the environment-only invocation used by android-emulator-runner.
export NEXUS_OLD_APK="$TMP/old.apk"
export NEXUS_CURRENT_APK="$TMP/current.apk"
export NEXUS_REPORT="$TMP/env-report.txt"
export NEXUS_GRADLE_FILE="$TMP/app.gradle.kts"
unset NEXUS_AAPT
sh "$VERIFY"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/env-report.txt"
grep -q 'asynchronous cold-start request accepted' "$TMP/env-report.txt"
[ "$(grep -c '^900s adb$' "$TMP/timeout-calls")" -ge 4 ]

# A package-manager broken pipe must trigger one emulator reboot and a clean retry.
NEXUS_TEST_PACKAGE_RECOVERY=1 sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/recovery-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt" >"$TMP/recovery.stdout" 2>"$TMP/recovery.stderr"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/recovery-report.txt"
grep -q 'Emulator rebooted; Android package manager is responsive again' "$TMP/recovery.stdout"
[ -f "$TMP/package-manager-recovered" ]

# A timed-out install must remain a hard failure and include actionable diagnostics.
if NEXUS_TEST_TIMEOUT_INSTALL=1 sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/timeout-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt" >"$TMP/timeout.stdout" 2>"$TMP/timeout.stderr"; then
  echo "Expected a simulated ADB install timeout to fail verification." >&2
  exit 1
fi
grep -q '^FAIL: installing previous signed APK (attempt 1/2) (exit status 124).' "$TMP/timeout-report.txt"
grep -q 'Timed out installing previous signed APK after 900 seconds' "$TMP/timeout.stderr"

# A logcat clear failure is non-fatal: app health is verified independently
# using the launched process ID and PID-scoped AndroidRuntime logs.
NEXUS_TEST_LOGCAT_CLEAR_FAIL=1 sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/logcat-clear-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt" >"$TMP/logcat-clear.stdout" 2>"$TMP/logcat-clear.stderr"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/logcat-clear-report.txt"
grep -q 'logcat buffer reset; continuing with PID-scoped crash checks' "$TMP/logcat-clear.stderr"

# A fatal exception from the launched app process must remain a hard failure.
if NEXUS_TEST_FATAL=1 sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/fatal-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt" >"$TMP/fatal.stdout" 2>"$TMP/fatal.stderr"; then
  echo "Expected a simulated app-process fatal exception to fail verification." >&2
  exit 1
fi
grep -q '^FAIL: checking app process for fatal exceptions and startup ANR (exit status 1).' "$TMP/fatal-report.txt"
grep -q 'fatal exception in the app process' "$TMP/fatal.stderr"

# Reject dangerously short install budgets instead of silently accepting them.
if NEXUS_ADB_INSTALL_TIMEOUT_SECONDS=30 sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/invalid-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt" 2>/dev/null; then
  echo "Expected an install timeout below the supported minimum to be rejected." >&2
  exit 1
fi

# A release with the same versionCode as the installed APK cannot be upgraded in place.
cat > "$TMP/non-increasing.gradle.kts" <<'EOF'
versionCode = 40
EOF
if sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/non-increasing-report.txt" "$TMP/non-increasing.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt" >"$TMP/non-increasing.stdout" 2>"$TMP/non-increasing.stderr"; then
  echo "Expected a non-increasing versionCode to fail upgrade verification." >&2
  exit 1
fi
grep -q '^FAIL: validating current version is newer than previous release (exit status 1).' "$TMP/non-increasing-report.txt"
grep -q 'must be greater than previous release versionCode 40' "$TMP/non-increasing.stderr"

printf '%s\n' "PASS: emulator upgrade verifier covers both invocation modes, bounded install timeouts, package-manager reboot recovery, non-fatal logcat reset failures, asynchronous cold-start monitoring and app-process crash detection."
