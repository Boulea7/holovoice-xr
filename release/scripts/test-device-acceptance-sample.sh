#!/usr/bin/env bash
# Self-tests for release/scripts/device-acceptance-sample.sh (T06).
#
# The sampler is a read-only adb evidence collector meant for a real PICO
# session. This test never touches a real device: it generates a fake `adb`
# that returns canned state/properties/meminfo/logcat, runs the sampler in a
# temporary evidence directory, and asserts every artifact is produced. It
# also covers the fail-fast paths when no device is authorized or adb is
# missing.
#
# Run: bash release/scripts/test-device-acceptance-sample.sh
#      (or: make test-release-scripts)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SAMPLER="$SCRIPT_DIR/device-acceptance-sample.sh"

if [[ ! -x "$SAMPLER" && ! -f "$SAMPLER" ]]; then
  echo "[FAIL] sampler not found: $SAMPLER" >&2
  exit 2
fi
chmod +x "$SAMPLER" 2>/dev/null || true

TMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/holovoice-t06-sampler-test.XXXXXX")"
cleanup() { rm -rf "$TMP_ROOT"; }
trap cleanup EXIT

FAKE_BIN="$TMP_ROOT/fakebin"
mkdir -p "$FAKE_BIN"

# Fake adb. FAKE_ADB_GETSTATE controls `adb get-state` (default: device).
cat > "$FAKE_BIN/adb" <<'FAKE_ADB_EOF'
#!/usr/bin/env bash
# Test double for adb used by test-device-acceptance-sample.sh.
args=("$@")
cmd="${args[0]:-}"
state="${FAKE_ADB_GETSTATE:-device}"
if [[ "$cmd" == "get-state" ]]; then
  printf '%s\n' "$state"
  exit 0
fi
if [[ "$cmd" == "devices" ]]; then
  echo "List of devices attached"
  echo "FAKESERIALTEST123 device product:fake model:Fake_Headset device:fake transport_id:1"
  exit 0
fi
if [[ "$cmd" == "shell" ]]; then
  if [[ "${args[1]:-}" == "getprop" ]]; then
    case "${args[2]:-}" in
      ro.product.model) echo "Fake Space Pro" ;;
      ro.product.manufacturer) echo "FakePICO" ;;
      ro.build.version.release) echo "15" ;;
      ro.build.version.sdk) echo "35" ;;
      *) echo "fake-value" ;;
    esac
    exit 0
  fi
  if [[ "${args[1]:-}" == "dumpsys" ]]; then
    if [[ "${args[2]:-}" == "package" ]]; then
      echo "  Package [dev.holovoice.xr] (abcd1234):"
      echo "    versionCode=2 minSdk=32 targetSdk=35"
      echo "    versionName=0.2.0"
      echo "    firstInstallTime=2026-12-04 10:00:00"
      echo "    lastUpdateTime=2026-12-04 18:00:00"
      echo "    Signing Key: certificate digest fake"
      exit 0
    fi
    if [[ "${args[2]:-}" == "meminfo" ]]; then
      echo "Applications Memory Usage (in Kilobytes):"
      echo "TOTAL PSS:   182345   TOTAL RSS:   298112   TOTAL SWAP PSS:    1200"
      exit 0
    fi
  fi
  if [[ "${args[1]:-}" == "ps" ]]; then
    echo "USER           PID  PPID     VSZ    RSS WCHAN            ADDR S NAME"
    echo "u0_a123       4242   900 1234567  298112 0                   0 S dev.holovoice.xr"
    exit 0
  fi
fi
if [[ "$cmd" == "logcat" ]]; then
  if [[ "${args[1]:-}" == "-d" ]]; then
    echo "fake crash buffer"
    exit 0
  fi
  echo "01-01 00:00:00.000  100  200 I HoloVoice: fake logcat line"
  exit 0
fi
echo "fake adb unhandled: $*" >&2
exit 0
FAKE_ADB_EOF
chmod +x "$FAKE_BIN/adb"

FAILURES=0
assert_pass() {
  local label="$1"
  shift
  if "$@"; then
    echo "PASS: $label"
  else
    echo "FAIL: $label" >&2
    FAILURES=$((FAILURES + 1))
  fi
}

# --- Scenario 1: two samples against a healthy fake device -------------------
EVID_OK="$TMP_ROOT/evidence-ok"
RUN1_LOG="$TMP_ROOT/run1.log"
if ADB="$FAKE_BIN/adb" SAMPLE_COUNT=2 INTERVAL_SEC=0 \
     bash "$SAMPLER" "$EVID_OK" >"$RUN1_LOG" 2>&1; then
  echo "PASS: happy-path sampler exits 0"
else
  echo "FAIL: happy-path sampler exited non-zero; log:" >&2
  cat "$RUN1_LOG" >&2
  FAILURES=$((FAILURES + 1))
fi

for artifact in device-readback.txt logcat-full.txt samples.log \
               crash-buffer-start.txt crash-buffer-end.txt meminfo-final.txt; do
  if [[ -s "$EVID_OK/$artifact" ]]; then
    echo "PASS: artifact populated: $artifact"
  else
    echo "FAIL: missing or empty artifact: $artifact" >&2
    FAILURES=$((FAILURES + 1))
  fi
done

assert_pass "readback records fake model" \
  grep -q "Fake Space Pro" "$EVID_OK/device-readback.txt"
assert_pass "readback records package version" \
  grep -q "versionName=0.2.0" "$EVID_OK/device-readback.txt"
assert_pass "samples log reaches sample 2/2" \
  grep -q "sample 2/2" "$EVID_OK/samples.log"
assert_pass "samples log records TOTAL PSS" \
  grep -q "TOTAL PSS" "$EVID_OK/samples.log"
assert_pass "samples log records matching process" \
  grep -q "dev.holovoice.xr" "$EVID_OK/samples.log"
assert_pass "full logcat stream captured" \
  grep -q "fake logcat line" "$EVID_OK/logcat-full.txt"
assert_pass "crash buffer snapshots captured" \
  grep -q "fake crash buffer" "$EVID_OK/crash-buffer-start.txt" \
  && grep -q "fake crash buffer" "$EVID_OK/crash-buffer-end.txt"

# --- Scenario 2: no authorized device -> fast failure, no readback -----------
EVID_NODEV="$TMP_ROOT/evidence-nodevice"
RUN2_LOG="$TMP_ROOT/run2.log"
if FAKE_ADB_GETSTATE=offline ADB="$FAKE_BIN/adb" \
     bash "$SAMPLER" "$EVID_NODEV" >"$RUN2_LOG" 2>&1; then
  echo "FAIL: no-device run should exit non-zero" >&2
  FAILURES=$((FAILURES + 1))
else
  echo "PASS: no-device path exits non-zero"
fi
assert_pass "no-device message is actionable" \
  grep -q "no authorized adb device" "$RUN2_LOG"
if [[ -e "$EVID_NODEV/device-readback.txt" ]]; then
  echo "FAIL: readback must not be written without a device" >&2
  FAILURES=$((FAILURES + 1))
else
  echo "PASS: no readback artifact without a device"
fi

# --- Scenario 3: adb binary missing -> exit 2 with guidance -----------------
RUN3_LOG="$TMP_ROOT/run3.log"
if ADB="$TMP_ROOT/no-such-adb" \
     bash "$SAMPLER" "$TMP_ROOT/evidence-noadb" >"$RUN3_LOG" 2>&1; then
  echo "FAIL: missing-adb run should exit non-zero" >&2
  FAILURES=$((FAILURES + 1))
else
  echo "PASS: missing-adb path exits non-zero"
fi
assert_pass "missing-adb message points at ADB override" \
  grep -q "adb not found on PATH" "$RUN3_LOG"

if [[ "$FAILURES" -ne 0 ]]; then
  echo "[FAIL] device-acceptance-sample.sh self-tests: $FAILURES failure(s)" >&2
  exit 1
fi
echo "device-acceptance-sample.sh self-tests passed (3 scenarios)."
