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
STATE="$NEXUS_TEST_TMP/installed-version"
case "$1" in
  install)
    case "$*" in
      *old.apk*) echo versionCode=40 > "$NEXUS_TEST_TMP/installed-version";;
      *current.apk*) echo versionCode=41 > "$NEXUS_TEST_TMP/installed-version";;
      *) echo "Unexpected APK install path: $*" >&2; exit 1;;
    esac
    ;;
  wait-for-device) exit 0;;
  shell)
    case "$2:$3" in
      dumpsys:package) cat "$NEXUS_TEST_TMP/installed-version";;
      pm:path) echo "package:/data/app/ai.wasti.nexus/base.apk";;
      am:start) printf "Status: ok\n";;
      pidof:ai.wasti.nexus) echo 1234;;
      *) echo "Unexpected adb shell command: $*" >&2; exit 1;;
    esac
    ;;
  logcat) exit 0;;
  *) echo "Unexpected adb command: $*" >&2; exit 1;;
esac
EOF
cat > "$TMP/bin/sleep" <<'EOF'
#!/bin/sh
exit 0
EOF
cat > "$TMP/bin/timeout" <<'EOF'
#!/bin/sh
printf '%s %s\\n' "$1" "$2" >> "$NEXUS_TEST_TMP/timeout-calls"
shift
exec "$@"
EOF
chmod +x "$TMP/android-sdk/build-tools/36.0.0/aapt" "$TMP/bin/adb" "$TMP/bin/sleep" "$TMP/bin/timeout"
export PATH="$TMP/bin:$PATH"
export ANDROID_HOME="$TMP/android-sdk"
export NEXUS_ADB_INSTALL_TIMEOUT_SECONDS=900

# Keep the original local CLI contract working.
sh "$VERIFY" "$TMP/old.apk" "$TMP/current.apk" "$TMP/cli-report.txt" "$TMP/app.gradle.kts" "$ANDROID_HOME/build-tools/36.0.0/aapt"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/cli-report.txt"
grep -q '^900s adb

# Exercise the environment-only invocation used by android-emulator-runner.
export NEXUS_OLD_APK="$TMP/old.apk"
export NEXUS_CURRENT_APK="$TMP/current.apk"
export NEXUS_REPORT="$TMP/env-report.txt"
export NEXUS_GRADLE_FILE="$TMP/app.gradle.kts"
unset NEXUS_AAPT
sh "$VERIFY"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/env-report.txt"

printf '%s\n' "PASS: emulator upgrade verifier accepts both five-argument CLI and environment-driven CI invocation."
 "$TMP/timeout-calls"

# Exercise the environment-only invocation used by android-emulator-runner.
export NEXUS_OLD_APK="$TMP/old.apk"
export NEXUS_CURRENT_APK="$TMP/current.apk"
export NEXUS_REPORT="$TMP/env-report.txt"
export NEXUS_GRADLE_FILE="$TMP/app.gradle.kts"
unset NEXUS_AAPT
sh "$VERIFY"
grep -q '^PASS: previous signed build upgraded in place;' "$TMP/env-report.txt"

printf '%s\n' "PASS: emulator upgrade verifier accepts both five-argument CLI and environment-driven CI invocation."
