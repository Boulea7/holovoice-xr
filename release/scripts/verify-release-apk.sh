#!/usr/bin/env bash
# Verify a HoloVoice release APK: zip alignment (16 KB page), APK signature
# schemes, and optional version readback. Used by release/SIGNING.md, the T30
# release runbook, and the CI signed-release job.
#
# Usage: verify-release-apk.sh <apk-path> [expected-version-name] [expected-version-code]
#
# Environment:
#   ANDROID_HOME      Android SDK root (defaults to ~/Library/Android/sdk)
#   BUILD_TOOLS_DIR   Explicit build-tools directory (defaults to newest installed)
#   JAVA_HOME         JDK used by apksigner (optional if java is on PATH)
set -euo pipefail

if [[ $# -lt 1 ]]; then
  echo "usage: $0 <apk-path> [expected-version-name] [expected-version-code]" >&2
  exit 2
fi

APK="$1"
EXPECTED_NAME="${2:-}"
EXPECTED_CODE="${3:-}"

if [[ ! -f "$APK" ]]; then
  echo "[FAIL] APK not found: $APK" >&2
  exit 1
fi

ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
if [[ -n "${BUILD_TOOLS_DIR:-}" ]]; then
    BUILD_TOOLS_DIR_RESOLVED="$BUILD_TOOLS_DIR"
else
    BUILD_TOOLS_DIR_RESOLVED="$(find "$ANDROID_HOME/build-tools" -maxdepth 1 -type d 2>/dev/null \
      | sort -V | tail -n 1 || true)"
fi
if [[ -z "$BUILD_TOOLS_DIR_RESOLVED" || ! -x "$BUILD_TOOLS_DIR_RESOLVED/apksigner" ]]; then
  echo "[FAIL] apksigner not found under $ANDROID_HOME/build-tools" >&2
  exit 1
fi
APKSIGNER="$BUILD_TOOLS_DIR_RESOLVED/apksigner"
ZIPALIGN="$BUILD_TOOLS_DIR_RESOLVED/zipalign"
AAPT2="$BUILD_TOOLS_DIR_RESOLVED/aapt2"

echo "== APK: $APK"
ls -lh "$APK"

echo "== zipalign (4-byte entries, 16 KB / 0x4000 page boundary for native libs)"
"$ZIPALIGN" -c -P 16 4 "$APK"
echo "zipalign OK"

echo "== APK signature verification"
"$APKSIGNER" verify --verbose --print-certs "$APK"

echo "== Badging / version readback"
BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null | grep -E "^package:" | head -n 1 || true)"
echo "$BADGING"
VERSION_NAME="$(printf '%s' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
VERSION_CODE="$(printf '%s' "$BADGING" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p")"
PACKAGE="$(printf '%s' "$BADGING" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
echo "package=$PACKAGE versionName=$VERSION_NAME versionCode=$VERSION_CODE"

if [[ -n "$EXPECTED_NAME" && "$VERSION_NAME" != "$EXPECTED_NAME" ]]; then
  echo "[FAIL] versionName mismatch: got '$VERSION_NAME', expected '$EXPECTED_NAME'" >&2
  exit 1
fi
if [[ -n "$EXPECTED_CODE" && "$VERSION_CODE" != "$EXPECTED_CODE" ]]; then
  echo "[FAIL] versionCode mismatch: got '$VERSION_CODE', expected '$EXPECTED_CODE'" >&2
  exit 1
fi
if [[ "$PACKAGE" != "dev.holovoice.xr" ]]; then
  echo "[FAIL] release package must be dev.holovoice.xr (no .debug suffix), got '$PACKAGE'" >&2
  exit 1
fi

echo "Release APK verification passed."
