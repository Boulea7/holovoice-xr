---
name: holovoice-spacepro
description: Set up, build, provision offline ARM64 ONNX models, and operate HoloVoice XR on PICO Space Pro (Android 16) with 4-tier compute routing (On-Device Offline, Mac LAN, Phone Companion Mic, Cloud Realtime) and GMS-free live bilingual translation.
---

# HoloVoice XR — PICO Space Pro Operations & Provisioning Skill

Use this playbook to build, install, provision 100% offline speech models, and run real-time speaker-anchored MR subtitles on PICO Space Pro (`B3110` / Snapdragon 8 Elite / Android 16, GMS-free).

## Architecture Overview

HoloVoice XR operates across **4 real compute tiers** (zero toy demo fallbacks, zero synthetic sine waves):

1. **Tier 1 — On-Device Offline (`离线端侧`, Zero Network)**:
   - Bundled `sherpa-onnx-static-link-onnxruntime-2.0.3.aar` (`arm64-v8a` only, ORT >= 1.24.4 fixing Android 16 Snapdragon 8 Elite `SIGILL #3490`, `16 KB` ELF `PT_LOAD 0x4000` aligned).
   - Models pushed via ADB to `/sdcard/Android/data/dev.holovoice.xr/files/models/` (never committed to git):
     - **VAD**: `ten-vad.onnx` (primary, 256-sample window) + `silero_vad_v5.onnx` (fallback, 512-sample window)
     - **1st-Pass Streaming ZH-EN + Punctuation ASR**: `sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05`
     - **2nd-Pass Multilingual + LangID + Emotion**: `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09`
     - **192-dim Bilingual Speaker Diarization & Wearer Voiceprint**: `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`
   - Real `AudioRecord` at 16 kHz PCM16 with selectable `UNPROCESSED` (recommended) / `CAMCORDER` / `MIC` inside `HoloVoiceAudioService` (`FOREGROUND_SERVICE_MICROPHONE`) so headset beamforming does not cancel people talking in front of you.
   - Online speaker clustering (`cosine threshold = 0.52`, EMA centroid updates, `>= 1.0s` clean speech gate to eliminate short-utterance `Speaker N` thrashing) + persistent local 192-dim `"me"` centroid in app `filesDir`.

2. **Tier 2 — Mac / PC LAN Offload (`Mac算力`)**:
   - Connects to `holovoice-daemon` on `127.0.0.1:9488` (via ADB reverse or `ssh -R`) or auto-discovered LAN mDNS `_holovoice._tcp.`.
   - Propagates `?channels=2` when dual-TX USB stereo split is enabled and retains a **1.0s PCM replay ring buffer** for seamless zero-word-loss failover to Tier 1 if LAN drops.

3. **Tier 3 — Phone Companion Mic (`手机伴侣`)**:
   - Interlocutor opens `http://<mac-ip>:9488/companion?code=<6-digit>` on their phone (or connects directly to Space Pro's embedded LAN WebSocket receiver at `ws://<spacepro-ip>:9490/ws/companion?source_role=interlocutor_mic`).

4. **Tier 4 — Cloud Realtime (`云端实时`)**:
   - Supports OpenAI Realtime GA (`gpt-4o-transcribe`), ByteDance Volcengine Doubao SAUC v3, and Deepgram Nova-3 — either via `holovoice-daemon` env vars or direct API keys stored privately on-device.

5. **Decoupled Real-Time Translation (100% GMS-Free — Never Uses Google ML Kit)**:
   - Clause-level prefix-commit translator works across ALL tiers:
     - Local OpenAI-compatible LLM (`http://127.0.0.1:8080/v1/chat/completions` running `HY-MT1.5-1.8B`, Mac Ollama `:11434`, or MLX)
     - Cloud OpenAI / Doubao Ark / DeepL / Custom OpenAI-compatible endpoints
   - In airplane mode without a local LLM running, reports truthful offline translation status (zero fake translations).

---

## Step-by-Step Provisioning Procedure

### 1. Download Verified AAR & Offline Models (Host)

From the root of `/path/to/holovoice-xr`:

```bash
# Download sherpa-onnx v2.0.3 static AAR + all 5 verified offline models into ~/.cache/holovoice-models/
./scripts/push-offline-models.sh --with-aar --download-only
```

### 2. Build & Verify 16 KB Aligned ARM64 APK

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
```

Verify APK `arm64-v8a` and 16 KB alignment:

```bash
zipalign -c -P 16 4 app/build/outputs/apk/debug/app-debug.apk
```

### 3. Install APK & Push Offline Models to PICO Space Pro

Replace `<serial>` with your wireless bridge (`127.0.0.1:15555`) or USB ADB serial:

```bash
adb -s <serial> install -r -g android/app/build/outputs/apk/debug/app-debug.apk
./scripts/push-offline-models.sh --serial <serial>
```

### 4. Optional: Start Mac Offload Daemon (`:9488`) + Wireless Reverse Tunnel

```bash
# Build & launch real local holovoice-daemon (zero demo mode)
cd engine
go build -o holovoice-daemon ./cmd/holovoice-daemon
./holovoice-daemon --provider local --listen 0.0.0.0:9488

# Tunnel :9488 over wireless ADB (never mix UsbFfs reverse on a wired serial!)
adb -s 127.0.0.1:15555 reverse tcp:9488 tcp:9488
```

### 5. Optional: Air-Gapped Local Translation (`127.0.0.1:8080`)

Run any OpenAI-compatible translator (`HY-MT1.5-1.8B` via `llama-server`, Ollama, or MLX) on port `:8080` (directly on Space Pro or reverse-tunneled from Mac via `adb -s 127.0.0.1:15555 reverse tcp:8080 tcp:8080`):

```bash
./scripts/push-offline-models.sh --with-hymt-info
```

### 6. First-Launch Checklist Inside Space Pro

1. Approve **Microphone (`RECORD_AUDIO`)** and **Camera (`CAMERA`)** runtime prompts on launch.
2. Open **Voiceprint Enrollment** -> speak naturally for **>= 2.5s** while the live VAD bar turns active -> locks your 192-dim CAM++ `"Me"` centroid locally.
3. Verify the compute tier pill shows **`离线端侧`** (or tap to switch to **`Mac算力`** / **`手机伴侣`** / **`云端实时`**).
4. In Spatial MR mode, look at an interlocutor to anchor subtitles at upper-chest height (or pinch **"钉在此处 / Pin Here"** / use the **Radial Seat Map**).
5. Pinch any speaker badge to rename (`记住声音 = 张三`) or export the live transcript as `SRT`, `WebVTT`, or `Markdown`.

---

## Troubleshooting

- **`ON_DEVICE_MODELS_MISSING` banner**: Re-run `./scripts/push-offline-models.sh --serial <serial>` and tap Refresh Models. For debug builds (`dev.holovoice.xr.debug`), confirm models exist in `/sdcard/Android/data/dev.holovoice.xr.debug/files/models/`.
- **Interlocutor voice sounds muffled**: Open Settings -> Audio Source -> switch to **`原始拾音 (UNPROCESSED)`** or **`环境麦克风 (CAMCORDER)`**.
- **LAN daemon requires pairing**: Run `POST http://127.0.0.1:9488/api/v1/pair/start` on the host, enter the 6-digit code in Settings -> Pairing Code to claim a Bearer token, or scan the Phone Companion QR.
- **No translation in airplane mode**: Start a local OpenAI-compatible server on `127.0.0.1:8080` (`HY-MT1.5-1.8B` GGUF) or configure a cloud endpoint when online.
