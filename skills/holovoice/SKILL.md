---
name: holovoice
description: Provision 100% offline ARM64 ONNX speech models (sherpa-onnx v2.0.3 SIGILL-safe), build and verify the 16 KB ELF-aligned PICO Space Pro APK, operate the 4-tier HoloVoice XR compute stack (On-Device Offline, Mac LAN :9488, Phone QR Companion, Cloud Realtime), and manage GMS-free real-time bilingual subtitles and 192-dim CAM++ speaker voiceprints.
---

# HoloVoice XR — Agent Setup, Provisioning & Operations Skill

Use this skill to install, provision, build, test, and operate **HoloVoice XR** (`v0.2.0`) end-to-end on **PICO Space Pro (`B3110` / Snapdragon 8 Elite `SM8850P` / Android 16, GMS-free)** and macOS / Linux hosts.

> **Hard Safety Rules**:
> - Never commit `*.aar`, `*.onnx`, `*.gguf`, or API keys to git.
> - Cloud ASR and translator credentials (`OPENAI_API_KEY`, `DOUBAO_API_KEY`, `DEEPGRAM_API_KEY`, `DEEPL_API_KEY`) must only come from environment variables or private device storage.
> - Legacy demo/mock modes and synthetic audio fallbacks have been completely removed in `v0.2.0` — always use real providers (`on_device`, `local`, `openai`, `doubao`, `deepgram`).
> - When tunneling over wireless ADB (`127.0.0.1:15555`), target `-s 127.0.0.1:15555` explicitly; never overwrite wireless TCP reverse rules with a wired USB serial (`UsbFfs` conflict).

---

## 1. Quick Reference: 4-Tier Compute & Endpoints

| Tier | Label | Transport / Endpoint | Stack |
| --- | --- | --- | --- |
| **Tier 1** | **On-Device Offline** (`离线端侧`) | Zero network (`AudioRecord` `UNPROCESSED` 16 kHz PCM16 + `HoloVoiceAudioService`) | `sherpa-onnx v2.0.3` static AAR (`TEN-VAD` / `Silero v5` + `X-ASR 480ms` + `SenseVoiceSmall` + `192-dim CAM++`) |
| **Tier 2** | **Mac / PC LAN** (`Mac算力`) | `holovoice-daemon` `:9488` (`_holovoice._tcp` mDNS + Bearer pairing or `adb reverse`) | `engine/local_asr/worker.py` (`:9489` HTTP / `:9490` WS; `sherpa` / `mlx-whisper` / `faster-whisper` / `whispercpp`) + SQLite `~/.local/share/holovoice/holovoice.db` |
| **Tier 3** | **Phone QR Companion** (`手机伴侣`) | Zero-install `GET /companion?code=<6-digit>` -> `/ws/companion?source_role=interlocutor_mic` OR headset direct `ws://<spacepro-ip>:9490/ws/companion` | Turns any phone browser on LAN into an interlocutor table mic with live bilingual subtitle mirror |
| **Tier 4** | **Cloud Realtime** (`云端实时`) | Direct WebSocket or via `holovoice-daemon` | OpenAI Realtime GA (`gpt-4o-transcribe`), Doubao SAUC v3 (`volc.seedasr.sauc.duration`), Deepgram Nova-3 (`multi`) |
| **Translator** | **GMS-Free Live Translation** | Clause-level prefix-commit (`ClausePrefixTranslator` / `internal/translate`) | Local `HY-MT1.5-1.8B` (`127.0.0.1:8080`), Mac Ollama (`:11434`), MLX, OpenAI, Doubao Ark, DeepL, or Custom |

---

## 2. Playbook A — Provision 100% Offline Space Pro Stack (Tier 1)

Run from the root of your `holovoice-xr` clone:

### Step 1: Download `sherpa-onnx v2.0.3` Static AAR & 5 Verified ONNX Models

```bash
# Downloads ~38.15 MiB static AAR into android/app/libs/ + ~315.3 MiB models into ~/.cache/holovoice-models/
./scripts/push-offline-models.sh --with-aar --download-only
```

Verified files provisioned by the script:
- `android/app/libs/sherpa-onnx-static-link-onnxruntime-2.0.3.aar` (gitignored, static ORT `>= 1.24.4` fixing Android 16 `SM8850P` `SIGILL #3490`)
- `ten-vad.onnx` (`0.32 MiB`) + `silero_vad_v5.onnx` (`2.21 MiB`)
- `sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05/` (`161.51 MiB` extracted)
- `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/` (`226.43 MiB` extracted)
- `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` (`26.97 MiB`, 192-dim bilingual speaker embeddings)

### Step 2: Build, Verify 16 KB ELF Alignment & Install APK

Requires **JDK 21** and Android SDK (`compileSdk 35`):

```bash
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon

# Verify 16 KB (0x4000) ELF page alignment
ZIPALIGN="$(find "$ANDROID_HOME/build-tools" -name zipalign | sort -V | tail -n 1)"
"$ZIPALIGN" -c -P 16 4 app/build/outputs/apk/debug/app-debug.apk

# Install onto PICO Space Pro (auto-grants RECORD_AUDIO / CAMERA permissions)
adb -s <adb-serial> install -r -g app/build/outputs/apk/debug/app-debug.apk
cd ..
```

### Step 3: Push Offline Models to Space Pro

```bash
# Pushes to /sdcard/Android/data/dev.holovoice.xr/files/models/
# and mirrors on-device to dev.holovoice.xr.debug if the debug APK is installed
./scripts/push-offline-models.sh --serial <adb-serial>
```

### Step 4: Optional Air-Gapped Local Translator (`HY-MT1.5-1.8B` on `127.0.0.1:8080`)

HoloVoice XR **never** uses Google ML Kit Translate. For 100% airplane-mode bilingual translation:

```bash
./scripts/push-offline-models.sh --with-hymt-info
# Run ARM64 llama-server on Space Pro (safe within ~4.25 GB Shared Space MemAvailable ceiling):
#   llama-server -m HY-MT1.5-1.8B-Q4_K_M.gguf --host 127.0.0.1 --port 8080 -t 4 -c 2048
# Or reverse-tunnel Mac Ollama / MLX / llama-server:
adb -s 127.0.0.1:15555 reverse tcp:8080 tcp:8080
```

---

## 3. Playbook B — Launch Tier 2 Mac LAN Offload + Tier 3 Phone QR Companion

### Step 1: Start Local Python ASR & 192-dim CAM++ Worker (`:9489` / `:9490`)

```bash
cd engine/local_asr
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
python3 worker.py --backend auto --model-dir ~/.cache/holovoice-models --http-port 9489 --ws-port 9490
```

Backends supported by `--backend`: `auto` (prefers `sherpa`), `sherpa`, `mlx-whisper` (Apple Silicon), `faster-whisper`, `whispercpp`.

### Step 2: Build & Run Go `holovoice-daemon` (`:9488`)

```bash
cd engine
go build -o holovoice-daemon ./cmd/holovoice-daemon
./holovoice-daemon \
  --provider local \
  --listen 0.0.0.0:9488 \
  --local-asr-url ws://127.0.0.1:9490/ws/asr \
  --local-asr-http-url http://127.0.0.1:9489 \
  --auth-mode lan \
  --translator auto \
  --target-lang en
```

### Step 3: Tunnel or Pair Space Pro & Phone Companion

- **Option 1 — Wireless ADB Reverse (Loopback Trusted, Zero Auth Friction)**:
  ```bash
  adb -s 127.0.0.1:15555 reverse tcp:9488 tcp:9488
  # Or via pico-space-pro-kit super-CLI:
  spacepro offline tunnel --profile holovoice
  ```
- **Option 2 — Direct LAN mDNS + 6-Digit Bearer Pairing**:
  ```bash
  # Mint a 6-digit pairing code on loopback (returns code + companion_path)
  curl -sS -X POST http://127.0.0.1:9488/api/v1/pair/start
  ```
  - On Space Pro, select the mDNS-discovered `_holovoice._tcp` host and enter the 6-digit code to claim a persistent Bearer token.
  - On any phone on the same Wi-Fi, scan the QR code or open `http://<mac-lan-ip>:9488/companion?code=<6-digit>` to stream `interlocutor_mic` audio and view live bilingual captions with zero app installation.

---

## 4. Playbook C — Cloud Realtime ASR & Live Operations

Set API keys via environment variables only:

```bash
# OpenAI Realtime GA
export OPENAI_API_KEY="<key>"
./holovoice-daemon --provider openai --listen :9488

# Volcengine Doubao SAUC v3
export DOUBAO_API_KEY="<key>"
export DOUBAO_RESOURCE_ID="volc.seedasr.sauc.duration"
./holovoice-daemon --provider doubao --listen :9488

# Deepgram Nova-3 Multilingual
export DEEPGRAM_API_KEY="<key>"
./holovoice-daemon --provider deepgram --listen :9488
```

### Live Inspection & Transcript Export (Loopback)

```bash
# Health check (provider readiness, 192-dim worker status, translator, auth, mDNS)
curl -sS http://127.0.0.1:9488/api/v1/health

# Live-switch target language or translator backend without dropping WS clients
curl -sS -X PATCH http://127.0.0.1:9488/api/v1/config \
  -H 'Content-Type: application/json' \
  -d '{"bilingual":true,"target_lang":"zh","translator":"local"}'

# Export finalized transcript as SRT, WebVTT, or Markdown
curl -sS "http://127.0.0.1:9488/api/v1/transcript?finals_only=true&format=md"
curl -sS "http://127.0.0.1:9488/api/v1/transcript?finals_only=true&format=srt"

# Companion spacepro CLI
spacepro captions run --provider local
spacepro captions speakers --json
spacepro captions enroll --name "Me" --capture-mic --duration 3s
```

---

## 5. Verification Suite (Before Pushing or Releasing)

```bash
# 1. Go engine vet, race tests, and pure-Go cross-builds
cd engine && go vet ./... && go test -race -count=1 ./...

# 2. Python local_asr syntax + unit tests
cd engine/local_asr && python3 -B -m py_compile diarizer.py worker.py tests/test_worker.py && python3 -B -m unittest discover -s tests -v

# 3. WebSpatial React 2.0 typecheck, Vitest, and production build
cd web && npm run typecheck && npm test && npm run build

# 4. Android unit tests, lintDebug, and 16 KB APK assembly
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon

# 5. Zero-leak security audit
make audit
```

---

## 6. Troubleshooting Matrix

| Symptom | Root Cause | Exact Fix |
| --- | --- | --- |
| **`SIGILL` native crash on PICO Space Pro** | Old `sherpa-onnx` (`<= 1.12.x`) with ORT `< 1.24.4` on Android 16 `SM8850P` | Re-fetch `sherpa-onnx-static-link-onnxruntime-2.0.3.aar` via `./scripts/push-offline-models.sh --with-aar --download-only` and rebuild |
| **`ON_DEVICE_MODELS_MISSING` banner** | Models not pushed or debug package `.debug` missing mirror | Run `./scripts/push-offline-models.sh --serial <serial>` and verify `/sdcard/Android/data/dev.holovoice.xr[.debug]/files/models/` |
| **Interlocutor standing in front sounds muffled** | Headset beamforming (`VOICE_COMMUNICATION`) cancels far-field voices | Open Engine Settings -> Audio Source -> select **`原始拾音 (UNPROCESSED)`** (default) or **`环境麦克风 (CAMCORDER)`** |
| **LAN daemon returns `401 Unauthorized`** | `--auth-mode lan` requires Bearer token on non-loopback requests | Mint a 6-digit code via `POST http://127.0.0.1:9488/api/v1/pair/start` and claim on Space Pro, or use `adb reverse tcp:9488 tcp:9488` |
| **Enrollment rejects with HTTP `400`** | Silent (`< -55 dBFS`), short (`< 500 ms`), or wrong embedding dimension (`!= 192`) | Speak clearly into a real microphone for `>= 2.5 s` while VAD bar is active |
| **No translations in airplane mode** | GMS-free device has no local translator running at `127.0.0.1:8080` | Start `HY-MT1.5-1.8B` via `llama-server` on `:8080` (keeps total RSS `< 2.5 GB` within `~4.25 GB` Shared Space headroom) |
