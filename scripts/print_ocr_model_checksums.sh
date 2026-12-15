#!/bin/sh
set -eu

BASE_URL="https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM

for language in ara urd; do
  case "$language" in
    ara) expected_size=1432056; expected_git_sha=c8d129c67821c1592cac46836686b057ecc203dc ;;
    urd) expected_size=1398718; expected_git_sha=715a159d4abea25294c82971be28be215b3d1c4a ;;
  esac
  file="$TMP_DIR/$language.traineddata"
  curl --fail --location --retry 3 --retry-all-errors --connect-timeout 20 --max-time 180 \
    "$BASE_URL/$language.traineddata" -o "$file"
  actual_size="$(wc -c < "$file" | tr -d ' ')"
  actual_git_sha="$(git hash-object "$file")"
  test "$actual_size" = "$expected_size" || {
    echo "$language model size mismatch: $actual_size != $expected_size" >&2
    exit 1
  }
  test "$actual_git_sha" = "$expected_git_sha" || {
    echo "$language model Git object pin mismatch." >&2
    exit 1
  }
  printf '%s size=%s git_blob=%s sha256=' "$language" "$actual_size" "$actual_git_sha"
  sha256sum "$file" | awk '{print $1}'
done
