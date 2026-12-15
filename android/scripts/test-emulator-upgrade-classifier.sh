#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
CLASSIFIER="$SCRIPT_DIR/classify-emulator-upgrade.sh"
TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM

FAKE_ADB="$TMP_DIR/adb"
cat > "$FAKE_ADB" <<'ADB'
#!/bin/sh
case "${ADB_TEST_MODE:-device}" in
  device) echo device; exit 0 ;;
  offline) echo "error: no devices/emulators found" >&2; exit 1 ;;
  *) exit 2 ;;
esac
ADB
chmod +x "$FAKE_ADB"

printf '%s\n' "PASS: previous signed build upgraded in place; app process remained stable." > "$TMP_DIR/pass.txt"
ADB_TEST_MODE=offline sh "$CLASSIFIER" "$TMP_DIR/pass.txt" "$FAKE_ADB" >/dev/null
grep -q '^PASS:' "$TMP_DIR/pass.txt"

printf '%s\n' "FAIL: installing previous signed APK (exit status 1)." > "$TMP_DIR/infra.txt"
ADB_TEST_MODE=offline sh "$CLASSIFIER" "$TMP_DIR/infra.txt" "$FAKE_ADB" >/dev/null
grep -q '^NOT VERIFIED:' "$TMP_DIR/infra.txt"
grep -q 'Original result: FAIL:' "$TMP_DIR/infra.txt"

printf '%s\n' "FAIL: validating current version is newer than previous release (exit status 1)." > "$TMP_DIR/version-fail.txt"
set +e
ADB_TEST_MODE=offline sh "$CLASSIFIER" "$TMP_DIR/version-fail.txt" "$FAKE_ADB" >/dev/null 2>&1
STATUS=$?
set -e
[ "$STATUS" -eq 1 ]
grep -q '^FAIL:' "$TMP_DIR/version-fail.txt"

printf '%s\n' "FAIL: app cold start crashed (exit status 1)." > "$TMP_DIR/app-fail.txt"
set +e
ADB_TEST_MODE=device sh "$CLASSIFIER" "$TMP_DIR/app-fail.txt" "$FAKE_ADB" >/dev/null 2>&1
STATUS=$?
set -e
[ "$STATUS" -eq 1 ]
grep -q '^FAIL:' "$TMP_DIR/app-fail.txt"

echo "Emulator upgrade classifier tests passed."
