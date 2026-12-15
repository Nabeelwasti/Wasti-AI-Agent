#!/bin/sh
set -eu

BASE_URL="https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM

for language in ara urd; do
  case "$language" in
    ara) expected_size=1432056; expected_git_sha=c8d129c67821c1592cac46836686b057ecc203dc; expected_sha256=e3206d3dc87fd50c24a0fb9f01838615911d25168f4e64415244b67d2bb3e729 ;;
    urd) expected_size=1398718; expected_git_sha=715a159d4abea25294c82971be28be215b3d1c4a; expected_sha256=62e8250ce2a994106e313a82e26a516a39e2cf159d0ce3c5b5008387fd0d555f ;;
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
  actual_sha256="$(sha256sum "$file" | awk '{print $1}')"
  test "$actual_sha256" = "$expected_sha256" || {
    echo "$language model SHA-256 mismatch." >&2
    exit 1
  }
  printf '%s size=%s sha256=%s\n' "$language" "$actual_size" "$actual_sha256"
done
