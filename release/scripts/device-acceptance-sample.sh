#!/usr/bin/env bash
# T06 real-device acceptance evidence sampler for HoloVoice XR.
#
# Runs on the Mac that is connected to the PICO headset (USB or wireless ADB).
# It only READS device state and streams logcat; it never installs packages,
# changes settings, starts the app, or sends input. The human operator runs the
# acceptance scenarios from release/DEVICE_ACCEPTANCE_CHECKLIST.md while this
# script records the 30-minute stability window.
#
# Evidence is written OUTSIDE the repository by default (the readback contains
# the device serial and certificate digests, which must never be committed):
#   ~/holovoice-t06-evidence/t06-<UTC timestamp>/
#
# Usage:
#   release/scripts/device-acceptance-sample.sh [evidence-dir]
#
# Environment overrides (mainly for script self-tests):
#   ADB=adb                 adb executable to use
#   PKG=dev.holovoice.xr    package to sample (use dev.holovoice.xr.debug for QA builds)
#   DURATION_MIN=30         total sampling window
#   INTERVAL_SEC=60         seconds between samples
#   SAMPLE_COUNT=N          if set, run exactly N samples (ignores duration math)
SAMPLE_COUNT="${SAMPLE_COUNT:-}"
set -euo pipefail

ADB_BIN="${ADB:-adb}"
PKG="${PKG:-dev.holovoice.xr}"
DURATION_MIN="${DURATION_MIN:-30}"
INTERVAL_SEC="${INTERVAL_SEC:-60}"

if [[ -n "${1:-}" ]]; then
  EVIDENCE_DIR="$1"
else
  STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
  # An exported EVIDENCE_DIR wins; otherwise use the private evidence root
  # outside the repository (the readback contains the device serial).
  EVIDENCE_DIR="${EVIDENCE_DIR:-$HOME/holovoice-t06-evidence/t06-${STAMP}}"
fi
mkdir -p "$EVIDENCE_DIR"

if ! command -v "$ADB_BIN" >/dev/null 2>&1; then
  echo "[FAIL] adb not found on PATH (set ADB=/path/to/adb)." >&2
  exit 2
fi

STATE="$("$ADB_BIN" get-state 2>/dev/null || true)"
if [[ "$STATE" != "device" ]]; then
  echo "[FAIL] no authorized adb device (get-state='$STATE'). Connect the headset and accept the USB debugging prompt." >&2
  exit 1
fi

echo "[T06] Evidence directory: $EVIDENCE_DIR"
echo "[T06] Package under test: $PKG"

# --- Static device / package readback (private evidence, do not commit) ------
{
  echo "# T06 device readback captured $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "## adb devices -l"
  "$ADB_BIN" devices -l || true
  echo
  echo "## build properties"
  for prop in ro.product.manufacturer ro.product.model ro.product.name \
              ro.build.version.release ro.build.version.sdk ro.build.display.id; do
    printf '%s=' "$prop"
    "$ADB_BIN" shell getprop "$prop" 2>/dev/null || true
  done
  echo
  echo "## package readback ($PKG)"
  "$ADB_BIN" shell dumpsys package "$PKG" 2>/dev/null \
    | grep -E "versionName|versionCode|applicationId|Package \[|firstInstallTime|lastUpdateTime|signatures|Signing Key" \
    || echo "package $PKG not found on device"
} > "$EVIDENCE_DIR/device-readback.txt" 2>&1

# Crash buffer snapshots around the window.
"$ADB_BIN" logcat -d -b crash -v time > "$EVIDENCE_DIR/crash-buffer-start.txt" 2>&1 || true

# --- Full logcat stream for the whole window --------------------------------
"$ADB_BIN" logcat -v time > "$EVIDENCE_DIR/logcat-full.txt" 2>&1 &
LOGCAT_PID=$!
cleanup() {
  kill "$LOGCAT_PID" 2>/dev/null || true
  wait "$LOGCAT_PID" 2>/dev/null || true
  "$ADB_BIN" logcat -d -b crash -v time > "$EVIDENCE_DIR/crash-buffer-end.txt" 2>&1 || true
  "$ADB_BIN" shell dumpsys meminfo "$PKG" > "$EVIDENCE_DIR/meminfo-final.txt" 2>&1 || true
  echo "[T06] Stopped. Evidence in $EVIDENCE_DIR"
}
trap cleanup EXIT INT TERM

if [[ -n "${SAMPLE_COUNT:-}" ]]; then
  SAMPLES="$SAMPLE_COUNT"
else
  SAMPLES="$(awk -v d="$DURATION_MIN" -v i="$INTERVAL_SEC" 'BEGIN { n = int(d * 60 / i); if (n < 1) n = 1; print n }')"
fi

SAMPLES_LOG="$EVIDENCE_DIR/samples.log"
echo "# T06 periodic samples: $(date -u +%Y-%m-%dT%H:%M:%SZ) start" > "$SAMPLES_LOG"
echo "# columns: sample utc_epoch utc_time | meminfo TOTAL PSS (KB) | matching processes" >> "$SAMPLES_LOG"

for ((i = 1; i <= SAMPLES; i++)); do
  NOW_EPOCH="$(date +%s)"
  NOW_UTC="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  MEM_SUMMARY="$("$ADB_BIN" shell dumpsys meminfo "$PKG" 2>/dev/null \
    | grep -E "TOTAL PSS|TOTAL RSS" | head -n 2 || true)"
  PROC_LINE="$("$ADB_BIN" shell ps -A 2>/dev/null | grep -F "$PKG" || true)"
  {
    echo "----- sample $i/$SAMPLES at $NOW_UTC (epoch $NOW_EPOCH) -----"
    printf '%s\n' "$MEM_SUMMARY"
    printf '%s\n' "$PROC_LINE"
  } >> "$SAMPLES_LOG"
  echo "[T06] sample $i/$SAMPLES @ $NOW_UTC"
  if [[ "$i" -lt "$SAMPLES" ]]; then
    sleep "$INTERVAL_SEC"
  fi
done

echo "[T06] Sampling window complete ($SAMPLES samples)."
