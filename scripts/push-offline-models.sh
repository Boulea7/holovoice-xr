#!/usr/bin/env bash
set -euo pipefail

# HoloVoice XR — 100% Offline GMS-Free Model & AAR Provisioning Script for PICO Space Pro
#
# Downloads verified Snapdragon 8 Elite / Android 16 compatible ONNX models into:
#   ~/.cache/holovoice-models/
# and pushes them via ADB to:
#   /sdcard/Android/data/dev.holovoice.xr/files/models/
# (plus mirrors on-device to dev.holovoice.xr.debug if the debug APK is installed).
#
# Usage:
#   ./scripts/push-offline-models.sh [--serial <adb-serial>] [--download-only] [--with-aar] [--with-hymt-info]

CACHE_DIR="${HOLOVOICE_MODEL_CACHE:-$HOME/.cache/holovoice-models}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
AAR_DIR="$REPO_ROOT/android/app/libs"
AAR_FILE="sherpa-onnx-static-link-onnxruntime-2.0.3.aar"
AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/${AAR_FILE}"

TEN_VAD_FILE="ten-vad.onnx"
TEN_VAD_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${TEN_VAD_FILE}"
TEN_VAD_SIZE=332211
TEN_VAD_SHA256="718cb7eef47e3cf5ddbe7e967a7503f46b8b469c0706872f494dfa921b486206"

SILERO_VAD_FILE="silero_vad_v5.onnx"
SILERO_VAD_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${SILERO_VAD_FILE}"
SILERO_VAD_SIZE=2313101
SILERO_VAD_SHA256="6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396"

XASR_DIR="sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05"
XASR_TAR="${XASR_DIR}.tar.bz2"
XASR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${XASR_TAR}"
XASR_SIZE=133895136
XASR_SHA256="fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74"

SENSEVOICE_DIR="sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09"
SENSEVOICE_TAR="${SENSEVOICE_DIR}.tar.bz2"
SENSEVOICE_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${SENSEVOICE_TAR}"
SENSEVOICE_SIZE=165783878
SENSEVOICE_SHA256="7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63"

# Note exact upstream GitHub release tag spelling ("speaker-recongition-models")
CAMPPLUS_FILE="3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
CAMPPLUS_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/${CAMPPLUS_FILE}"
CAMPPLUS_SIZE=28281165
CAMPPLUS_SHA256="53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"

SERIAL="${ADB_SERIAL:-}"
DOWNLOAD_ONLY=0
WITH_AAR=0
SHOW_HYMT_INFO=0
PRINT_MANIFEST=0
VERIFY_CHECKSUMS=1
TARGET_PACKAGE="dev.holovoice.xr"

# Prints the verified model manifest as JSON lines. The values must stay in sync with
# android/app/src/main/kotlin/dev/holovoice/xr/models/ModelCatalog.kt (T23 in-app installer).
print_manifest() {
  local id file url size sha
  local rows=(
    "ten-vad|$TEN_VAD_FILE|$TEN_VAD_URL|$TEN_VAD_SIZE|$TEN_VAD_SHA256"
    "silero-vad|$SILERO_VAD_FILE|$SILERO_VAD_URL|$SILERO_VAD_SIZE|$SILERO_VAD_SHA256"
    "x-asr-streaming|$XASR_TAR|$XASR_URL|$XASR_SIZE|$XASR_SHA256"
    "sensevoice|$SENSEVOICE_TAR|$SENSEVOICE_URL|$SENSEVOICE_SIZE|$SENSEVOICE_SHA256"
    "campplus|$CAMPPLUS_FILE|$CAMPPLUS_URL|$CAMPPLUS_SIZE|$CAMPPLUS_SHA256"
  )
  for row in "${rows[@]}"; do
    IFS='|' read -r id file url size sha <<<"$row"
    printf '{"id":"%s","file":"%s","url":"%s","sizeBytes":%s,"sha256":"%s"}\n' \
      "$id" "$file" "$url" "$size" "$sha"
  done
}

verify_artifact() {
  local dest="$1" expected_size="$2" expected_sha="$3" label="$4"
  if [[ ! -s "$dest" ]]; then
    echo "[verify][FAIL] $label missing: $dest" >&2
    return 1
  fi
  local actual_size actual_sha
  actual_size="$(stat -f%z "$dest" 2>/dev/null || stat -c%s "$dest")"
  if [[ "$actual_size" != "$expected_size" ]]; then
    echo "[verify][FAIL] $label size mismatch: expected $expected_size got $actual_size ($dest)" >&2
    return 1
  fi
  actual_sha="$(shasum -a 256 "$dest" | awk '{print $1}')"
  if [[ "$actual_sha" != "$expected_sha" ]]; then
    echo "[verify][FAIL] $label SHA-256 mismatch: expected $expected_sha got $actual_sha ($dest)" >&2
    echo "  Remove the file and re-run to re-download: $dest" >&2
    return 1
  fi
  echo "[verify][ok] $label ($actual_size bytes)"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial|-s)
      SERIAL="$2"
      shift 2
      ;;
    --package)
      TARGET_PACKAGE="$2"
      shift 2
      ;;
    --download-only)
      DOWNLOAD_ONLY=1
      shift
      ;;
    --with-aar)
      WITH_AAR=1
      shift
      ;;
    --with-hymt-info)
      SHOW_HYMT_INFO=1
      shift
      ;;
    --print-manifest)
      PRINT_MANIFEST=1
      shift
      ;;
    --no-verify)
      VERIFY_CHECKSUMS=0
      shift
      ;;
    --help|-h)
      cat <<'USAGE'
HoloVoice XR — Push Verified Offline ONNX Models to PICO Space Pro

Options:
  --serial, -s <serial>  ADB device serial (e.g. 127.0.0.1:15555 or USB serial)
  --package <pkg>        Primary Android package (default: dev.holovoice.xr)
  --download-only        Download & extract into ~/.cache/holovoice-models only
  --with-aar             Also download sherpa-onnx-static-link-onnxruntime-2.0.3.aar into android/app/libs/
  --with-hymt-info       Print offline local translator (HY-MT1.5-1.8B GGUF / llama-server :8080) guide
  --print-manifest       Print the verified model manifest as JSON lines (id/url/size/sha256) and exit
  --no-verify            Skip SHA-256/size verification of downloaded artifacts
  --help|-h              Show this help
USAGE
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 1
      ;;
  esac
done

if [[ "$PRINT_MANIFEST" -eq 1 ]]; then
  print_manifest
  exit 0
fi

download_file() {
  local dest="$1"
  local url="$2"
  if [[ -s "$dest" ]]; then
    echo "[cached] $dest ($(du -h "$dest" | awk '{print $1}'))"
    return 0
  fi
  echo "[fetch]  $url -> $dest"
  curl -fL --retry 3 --retry-delay 2 -C - -o "$dest" "$url"
}

mkdir -p "$CACHE_DIR"

if [[ "$WITH_AAR" -eq 1 ]]; then
  mkdir -p "$AAR_DIR"
  download_file "$AAR_DIR/$AAR_FILE" "$AAR_URL"
fi

echo "==> Step 1: Ensuring verified GMS-free offline ONNX models in $CACHE_DIR"
download_file "$CACHE_DIR/$TEN_VAD_FILE" "$TEN_VAD_URL"
download_file "$CACHE_DIR/$SILERO_VAD_FILE" "$SILERO_VAD_URL"
download_file "$CACHE_DIR/$CAMPPLUS_FILE" "$CAMPPLUS_URL"
download_file "$CACHE_DIR/$XASR_TAR" "$XASR_URL"
download_file "$CACHE_DIR/$SENSEVOICE_TAR" "$SENSEVOICE_URL"

if [[ "$VERIFY_CHECKSUMS" -eq 1 ]]; then
  echo "==> Step 1b: Verifying artifact sizes and SHA-256 digests"
  verify_artifact "$CACHE_DIR/$TEN_VAD_FILE" "$TEN_VAD_SIZE" "$TEN_VAD_SHA256" "ten-vad"
  verify_artifact "$CACHE_DIR/$SILERO_VAD_FILE" "$SILERO_VAD_SIZE" "$SILERO_VAD_SHA256" "silero-vad"
  verify_artifact "$CACHE_DIR/$CAMPPLUS_FILE" "$CAMPPLUS_SIZE" "$CAMPPLUS_SHA256" "campplus"
  verify_artifact "$CACHE_DIR/$XASR_TAR" "$XASR_SIZE" "$XASR_SHA256" "x-asr-streaming"
  verify_artifact "$CACHE_DIR/$SENSEVOICE_TAR" "$SENSEVOICE_SIZE" "$SENSEVOICE_SHA256" "sensevoice"
fi

if [[ ! -s "$CACHE_DIR/$XASR_DIR/encoder.int8.onnx" ]]; then
  echo "[extract] $XASR_TAR"
  tar -xjf "$CACHE_DIR/$XASR_TAR" -C "$CACHE_DIR"
fi

if [[ ! -s "$CACHE_DIR/$SENSEVOICE_DIR/model.int8.onnx" ]]; then
  echo "[extract] $SENSEVOICE_TAR"
  tar -xjf "$CACHE_DIR/$SENSEVOICE_TAR" -C "$CACHE_DIR"
fi

if [[ "$SHOW_HYMT_INFO" -eq 1 ]]; then
  cat <<'HYMT'

==> Optional 100% Air-Gapped Local Translation Pack (HY-MT1.5-1.8B GGUF / 127.0.0.1:8080)
HoloVoice XR NEVER uses Google ML Kit Translate (blocked on China-retail GMS-free Space Pro).
For 100% airplane-mode offline translation without a Mac:
  1. Download Tencent HY-MT1.5-1.8B Q4_K_M GGUF (~1.1 GB) into ~/.cache/holovoice-models/translator/
  2. Push & launch ARM64 llama-server on Space Pro (or Mac Ollama / MLX via ADB reverse :8080):
       llama-server -m HY-MT1.5-1.8B-Q4_K_M.gguf --host 127.0.0.1 --port 8080 -t 4 -c 2048
  3. HoloVoice XR automatically probes http://127.0.0.1:8080/v1/models and enables live
     clause-level prefix-commit translation with zero cloud dependency.
  4. When no local translator is running in airplane mode, HoloVoice XR reports truthful
     offline translation status instead of faking translations.
HYMT
fi

if [[ "$DOWNLOAD_ONLY" -eq 1 ]]; then
  echo "==> Download complete (--download-only)."
  exit 0
fi

ADB=(adb)
if [[ -n "$SERIAL" ]]; then
  ADB=(adb -s "$SERIAL")
elif adb devices | grep -q "127.0.0.1:15555[[:space:]]device"; then
  ADB=(adb -s 127.0.0.1:15555)
fi

echo "==> Step 2: Verifying ADB target (${ADB[*]})"
"${ADB[@]}" get-state >/dev/null

REMOTE_BASE="/sdcard/Android/data/${TARGET_PACKAGE}/files/models"
echo "==> Step 3: Pushing offline models to ${REMOTE_BASE}"
"${ADB[@]}" shell "mkdir -p '${REMOTE_BASE}/${XASR_DIR}' '${REMOTE_BASE}/${SENSEVOICE_DIR}'"

"${ADB[@]}" push "$CACHE_DIR/$TEN_VAD_FILE" "${REMOTE_BASE}/${TEN_VAD_FILE}"
"${ADB[@]}" push "$CACHE_DIR/$SILERO_VAD_FILE" "${REMOTE_BASE}/${SILERO_VAD_FILE}"
"${ADB[@]}" push "$CACHE_DIR/$CAMPPLUS_FILE" "${REMOTE_BASE}/${CAMPPLUS_FILE}"

for f in encoder.int8.onnx decoder.onnx joiner.int8.onnx tokens.txt bpe.model; do
  if [[ -f "$CACHE_DIR/$XASR_DIR/$f" ]]; then
    "${ADB[@]}" push "$CACHE_DIR/$XASR_DIR/$f" "${REMOTE_BASE}/${XASR_DIR}/$f"
  fi
done

for f in model.int8.onnx tokens.txt; do
  if [[ -f "$CACHE_DIR/$SENSEVOICE_DIR/$f" ]]; then
    "${ADB[@]}" push "$CACHE_DIR/$SENSEVOICE_DIR/$f" "${REMOTE_BASE}/${SENSEVOICE_DIR}/$f"
  fi
done

# Mirror on-device (fast UFS copy) to dev.holovoice.xr.debug if installed (debug APK uses .debug suffix)
if [[ "$TARGET_PACKAGE" == "dev.holovoice.xr" ]] && "${ADB[@]}" shell pm list packages dev.holovoice.xr.debug | grep -q "dev.holovoice.xr.debug"; then
  DEBUG_BASE="/sdcard/Android/data/dev.holovoice.xr.debug/files/models"
  echo "==> Step 4: Mirroring models on-device to ${DEBUG_BASE} for debug build"
  "${ADB[@]}" shell "mkdir -p '${DEBUG_BASE}' && cp -r '${REMOTE_BASE}/.' '${DEBUG_BASE}/'"
fi

echo "==> Step 5: Verifying pushed models on Space Pro"
"${ADB[@]}" shell "ls -lh '${REMOTE_BASE}' '${REMOTE_BASE}/${XASR_DIR}' '${REMOTE_BASE}/${SENSEVOICE_DIR}'"
echo ""
echo "Done! HoloVoice XR 100% Offline On-Device models are ready on Space Pro."
echo "Optional offline translation tip: run '$0 --with-hymt-info' for HY-MT1.5-1.8B (:8080) air-gapped setup."
