# HoloVoice XR

**100% Offline On-Device ARM64 Spatial Captions, 192-dim CAM++ Speaker Diarization, Real-Time Bilingual Translation & Lip-Motion MR Subtitles for PICO Space Pro**  
**面向 PICO Space Pro 的 100% 离线端侧 ARM64 空间字幕、192 维 CAM++ 声纹分离、实时双语翻译与唇动锚定 MR 字幕系统**

[![License: MIT](https://img.shields.io/badge/License-MIT-38BDF8.svg)](./LICENSE)
[![On-Device ARM64](https://img.shields.io/badge/On--Device-sherpa--onnx%20v2.0.3%20(SIGILL--Safe)-10B981.svg)](./docs/OFFLINE_MODELS_AND_LATENCY.md)
[![PICO OS 6](https://img.shields.io/badge/PICO%20OS%206-Spatial%20Compose%206.3.4-A78BFA.svg)](./android/app/build.gradle.kts)
[![WebSpatial 2.0](https://img.shields.io/badge/WebSpatial%202.0-React%2019-34D399.svg)](./web/package.json)
[![Go Daemon](https://img.shields.io/badge/Go%201.24-Daemon%20v0.2.0-00ADD8.svg)](./engine/go.mod)
[![16KB ELF Aligned](https://img.shields.io/badge/Android%2016-16KB%20ELF%20%2B%20PXRC--R1001-F472B6.svg)](./.github/workflows/ci.yml)
[![PICO Space Program 2026](https://img.shields.io/badge/PICO%20Space%20Program-2026%20Ready-EC4899.svg)](./docs/CONTEST_SUBMISSION_KIT.md)

---

## Overview / 项目简介

**HoloVoice XR** turns live face-to-face conversations, cross-language meetings, and noisy rooms into rock-steady, speaker-anchored **Cloud Crystal** mixed-reality subtitles on **PICO Space Pro (`B3110` / Snapdragon 8 Elite `SM8850P` / Android 16, GMS-free)** — with **zero synthetic demo scripts**, **zero Google ML Kit dependencies**, and **full airplane-mode capability**.

1. **100% Offline On-Device Snapdragon 8 Elite ARM64 Speech Stack (`离线端侧`)**: Runs natively inside PICO Space Pro via **`sherpa-onnx-static-link-onnxruntime-2.0.3.aar`** (bundled static ORT `>= 1.24.4` fixing Android 16 `SM8850P` `SIGILL #3490`, `arm64-v8a` only, `16 KB (0x4000)` ELF aligned) with **`TEN-VAD`** (+ `Silero VAD v5` fallback), **`X-ASR 480ms` streaming ZH-EN Zipformer**, **`SenseVoiceSmall` 2nd-pass multilingual + LangID + emotion refinement**, and **`3D-Speaker CAM++` 192-dim bilingual speaker diarization**.
2. **Real-Time GMS-Free Bilingual Translation (`无 GMS 实时双语翻译`)**: Clause-level prefix-commit interpreter (`ClausePrefixTranslator` on Android + `internal/translate` on Go) locks completed clauses so live MR translations never jump. Works 100% offline with local OpenAI-compatible **`tencent/HY-MT1.5-1.8B`** (`127.0.0.1:8080`), Mac **Ollama / MLX**, or online with **OpenAI**, **Volcengine Doubao Ark**, **DeepL**, and custom endpoints — never relying on Google ML Kit.
3. **4-Tier Seamless Compute Offload (`四级算力无缝流转`)**: Automatically routes and fails over with a **1.0-second PCM16 replay ring buffer** (`32 KB` mono / `64 KB` stereo, zero lost words) across **Tier 1 On-Device Offline (`离线端侧`)** ↔ **Tier 2 Mac LAN (`Mac算力`, `:9488` + `_holovoice._tcp` mDNS + 6-digit Bearer pairing)** ↔ **Tier 3 Phone QR Companion (`手机伴侣`, zero-install mobile `/companion` HTML5 mic + headset direct `:9490/ws/companion`)** ↔ **Tier 4 Cloud Realtime (`云端实时`, OpenAI Realtime GA / ByteDance Doubao SAUC v3 / Deepgram Nova-3)**.
4. **PICO `SpatialML` / Camera2 Cranium-Anchored Lip-Motion MR Subtitles (`空间原位防抖锚定`)**: Anchors each speaker's bilingual card at upper-chest height (**`y - 0.32 m`** below the eye-line/cranium, **never** chin landmark 152 so cards never bounce while talking), registered at exact camera exposure timestamps (`StagePoseHistory.atCapture`), smoothed with a **3D One-Euro filter + `2 cm` deadzone**, and speaker-locked via **`jawOpen` lip-motion ↔ VAD cross-correlation** — with instant **Gaze-Pin `WorldAnchor`**, **9/10/12/2/3 o'clock Radial Seat Map**, and **Peripheral HUD (`>= 32°` off-FOV edge chevrons)** fallbacks in Shared Space or camera-off sessions.

**HoloVoice XR** 将面对面交谈、跨语种会议与嘈杂展台转化为 PICO Space Pro 上通透沉稳的 **Cloud Crystal** 空间双语字幕：无需联网即可在骁龙 8 Elite (`SM8850P`) 端侧完成 **VAD + 480ms 双语流式识别 + SenseVoice 多语种精修 + 192 维 CAM++ 声纹分离 + 本地实时翻译**；同时支持 **端侧离线 ↔ Mac 局域网算力 ↔ 手机扫码伴侣麦 ↔ 云端实时引擎** 四级算力无缝容灾切换，并通过 **颅骨锚定防抖 + 唇动 VAD 关联** 将每个人的字幕稳稳挂在其胸前上方，彻底告别虚拟演示脚本与漂移抖动。

---

## Live Spatial MR Preview / 实机空间演示

<p align="center">
  <img src="./docs/media/holovoice-xr-preview.webp" alt="HoloVoice XR real PICO Space Pro on-headset spatial MR capture — 100% offline ARM64 Cloud Crystal HUD and Phone Companion modal" width="100%" />
</p>

> **Real PICO Space Pro On-Headset Capture (`100% Offline ARM64` + Phone Companion Modal)** — Watch the full `1920×1080 @ 30fps` showcase video (`holovoice-xr-showcase.mp4`) and download prebuilt APKs, cross-platform `holovoice-daemon` binaries, and Vibe Lab banners in [**GitHub Release `v0.2.0`**](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0).

| On-Device Offline Cloud Crystal HUD (`端侧 ARM64 离线引擎就绪`) | Zero-Install Phone Companion Modal (`手机伴侣麦`) |
| :---: | :---: |
| ![HoloVoice XR On-Device Offline Cloud Crystal HUD](./docs/media/holovoice-xr-poster.png) | ![HoloVoice XR Phone Companion Modal](./docs/media/holovoice-xr-qr-poster.png) |

*All on-headset showcase captures are privacy-scrubbed for public release (pairing QR, temporary LAN IP, and 6-digit pairing code blurred).*

---

## System Architecture / 四级算力与空间锚定架构

```mermaid
flowchart LR
    subgraph Input["Audio & Perception Input / 真实声学与空间感知"]
        MIC["Space Pro AudioRecord\n16kHz PCM16 UNPROCESSED/CAMCORDER\nHoloVoiceAudioService (FGS Mic)"]
        PHONE["Phone Companion Browser\nGET /companion?code=... (Zero-Install)\nor Direct WS :9490/ws/companion"]
        PERC["PICO OS 6 Perception\nCamera2/SpatialML Cranium + jawOpen\nHMD / Eye / 6DoF Controller Tracking"]
    end

    subgraph Tier1["Tier 1: On-Device Offline (Zero Network) / 离线端侧"]
        SHERPA["sherpa-onnx v2.0.3 Static AAR (ARM64)\nTEN-VAD -> X-ASR 480ms -> SenseVoiceSmall\n+ 192-dim CAM++ (VoiceprintStore)"]
        MT1["ClausePrefixTranslator (GMS-Free)\nLocal HY-MT1.5-1.8B (:8080)\nOllama / MLX / OpenAI / Doubao / DeepL"]
        ANCHOR["SpatialAnchorEngine\nCranium y-0.32m + StagePoseHistory\nOne-Euro 3D + 2cm Deadzone + Lip-VAD"]
        SHERPA --> MT1
        SHERPA --> ANCHOR
    end

    subgraph Tier24["Tiers 2-4: Mac LAN & Cloud Offload / 局域网与云端扩展"]
        DAEMON["holovoice-daemon (Go 1.24, :9488)\nSQLite Voiceprints + mDNS _holovoice._tcp\n6-Digit Bearer Auth + /companion + SSE/WS"]
        WORKER["local_asr/worker.py (:9489 / :9490)\nsherpa-onnx / mlx-whisper / faster-whisper\nwhisper.cpp + 192-dim CAM++ /v1/embed"]
        CLOUD["Cloud Realtime Providers\nOpenAI Realtime GA (gpt-4o-transcribe)\nDoubao SAUC v3 | Deepgram Nova-3"]
        DAEMON <--> WORKER
        DAEMON <--> CLOUD
    end

    subgraph Surfaces["Spatial Surfaces / 多窗口空间界面"]
        APK["PICO OS 6 Spatial Compose 6.3.4 APK\nMain HUD + Detached Transcript Window\n+ Full Space MR Stage (WorldAnchor)"]
        WEB["WebSpatial React 2.0 Client\nSpatial MR + Bilingual Dialogue + Feishu Drawer"]
        CLI["spacepro captions CLI & --ndjson"]
    end

    MIC --> SHERPA
    MIC -. "1.0s PCM Replay Ring Failover" .-> DAEMON
    PHONE --> DAEMON
    PHONE --> SHERPA
    PERC --> ANCHOR
    MT1 --> APK
    ANCHOR --> APK
    DAEMON --> APK
    DAEMON --> WEB
    DAEMON --> CLI
```

---

## 4-Tier Compute Offload Matrix / 四级算力路由矩阵

| Tier / 层级 | Mode / 标签 | Transport & Endpoint / 传输与端点 | ASR + Diarization Stack / 识别与声纹栈 | Translation / 实时翻译 | Best For / 适用场景 |
| --- | --- | --- | --- | --- | --- |
| **Tier 1** | **On-Device Offline** (`离线端侧`) | Zero network (`AudioRecord` `UNPROCESSED` 16 kHz PCM16 inside `HoloVoiceAudioService`) | `sherpa-onnx v2.0.3` (`TEN-VAD` / `Silero v5` + `X-ASR 480ms` + `SenseVoiceSmall` + `CAM++ 192d`) | Local `HY-MT1.5-1.8B` (`127.0.0.1:8080`) or cloud when online | Flights, conferences, strict air-gapped privacy, instant standalone boot |
| **Tier 2** | **Mac / PC LAN Offload** (`Mac算力`) | `holovoice-daemon` `:9488` via `_holovoice._tcp` mDNS + 6-digit Bearer pairing or loopback `adb reverse` (`?channels=2` stereo split supported) | `local_asr/worker.py` (`sherpa-onnx` / `mlx-whisper` / `faster-whisper` / `whisper.cpp` + 192-dim CAM++ `/v1/embed` + SQLite vault) | Mac Ollama (`:11434`), MLX, `HY-MT1.5-1.8B`, or cloud APIs | Long meetings, `whisper-large-v3-turbo` accuracy, zero headset thermal load |
| **Tier 3** | **Phone QR Companion** (`手机伴侣`) | Scan QR -> `GET /companion?code=...` (HTML5 zero-install) -> `/ws/companion?source_role=interlocutor_mic` OR headset direct `ws://<spacepro-ip>:9490/ws/companion` | Interlocutor audio tagged as `interlocutor_mic` with live bilingual mirror on phone screen | Shared with Tier 1 / Tier 2 / Tier 4 active translator | Noisy expos & restaurants where placing a phone on the table isolates the interlocutor |
| **Tier 4** | **Cloud Realtime** (`云端实时`) | Direct on-device WebSocket or via `holovoice-daemon` (`OPENAI_API_KEY` / `DOUBAO_API_KEY` / `DEEPGRAM_API_KEY`) | **OpenAI Realtime GA** (`gpt-4o-transcribe` / `gpt-realtime`), **Doubao SAUC v3** (`volc.seedasr.sauc.duration`), **Deepgram Nova-3** (`multi` + diarization) | Decoupled `ClausePrefixTranslator` / Go `internal/translate` (`auto\|local\|ollama\|mlx\|openai\|doubao\|deepl\|none`) | Low-latency multi-accent global rooms when online |

> **Zero-Word-Loss Failover**: `PcmReplayRingBuffer` continuously retains the latest **1.0 s** of live PCM16 microphone audio (`32,000` bytes mono / `64,000` bytes stereo). If Wi-Fi or Mac LAN drops mid-sentence, HoloVoice replays the buffered audio straight into Tier 1 On-Device ASR without clipping the utterance.

---

## Core Engineering Highlights / 核心工程特性

### 1. Android 16 `SM8850P` `SIGILL`-Safe Offline Speech & Unified 192-dim CAM++
- **Pinned `sherpa-onnx v2.0.3` Static AAR**: Bundles ONNX Runtime `>= 1.24.4` to eliminate the Android 16 + Snapdragon 8 Elite `SIGILL` crash (`k2-fsa/sherpa-onnx#3490`), compiled for `arm64-v8a` only with `jniLibs.useLegacyPackaging = false` and verified `16 KB (0x4000)` ELF `PT_LOAD` page alignment.
- **No Headset Beamforming Cancellation (`AudioSource.UNPROCESSED`)**: Standard `VOICE_COMMUNICATION` aggressively cancels voices standing in front of the wearer. HoloVoice defaults to `MediaRecorder.AudioSource.UNPROCESSED` with automatic fallback (`UNPROCESSED` -> `CAMCORDER` -> `MIC`) inside Android 16's `FOREGROUND_SERVICE_MICROPHONE` (`HoloVoiceAudioService`).
- **True VAD-Gated 2.5s Voiceprint Enrollment**: Captures `>= 2500 ms` of real VAD-confirmed speech (`rms >= 0.015`), computes a 3-window L2-normalized **192-dim CAM++** centroid, persists it offline (`filesDir/holovoice_voiceprints.json` on Space Pro & SQLite `~/.local/share/holovoice/holovoice.db` on Mac), and applies a `>= 1.0 s` clean-speech cluster gate + `400 ms` anti-flicker hysteresis to stop short-utterance `Speaker N` thrashing.
- Full model URLs, verified byte sizes, RAM/thermal budgets (`~4.25 GB` Shared Space `MemAvailable` discipline), and latency benchmarks live in [**`docs/OFFLINE_MODELS_AND_LATENCY.md`**](./docs/OFFLINE_MODELS_AND_LATENCY.md).

### 2. Cranium-Anchored Lip-Motion MR Subtitles (Zero Chin Bounce)
- **Cranium-Derived Upper-Chest Anchor (`y - 0.32 m`)**: Anchor vertical position comes strictly from eye-line midpoint `(leftEye + rightEye) / 2` (or upper `35%` of the face rect) — **never chin landmark 152** — so subtitles stay stationary while the speaker's jaw moves.
- **Exposure-Time Pose Registration + One-Euro 3D Filter**: `StagePoseHistory.atCapture(sensorTimestampNs)` interpolates 6DoF HMD pose (position lerp + quaternion slerp) at the exact camera capture clock, then applies a **3D One-Euro adaptive filter** (`minCutoffHz = 1.1 Hz`, `beta = 0.35`, `dCutoffHz = 1.0 Hz`) with a **`2 cm` (`0.02 m`) Euclidean deadzone**.
- **Lip-Motion `jawOpen` ↔ VAD Speaker Lock**: `LipMotionVadCorrelator` cross-correlates per-face temporal mouth-to-eye `jawOpen` energy against real VAD energy over a `1800 ms` window (`<= 160 ms` exposure skew, `>= 0.55` cosine lock threshold) to bind `SpeakerID <-> FaceTrackID`.
- **4-Mode Graceful Fallbacks**: Automatically degrades from **Face Track (`Full Space MR Stage`)** -> **1-Pinch / 6DoF Trigger Gaze-Pin `WorldAnchor`** -> **Radial Seat Map (`9 / 10 / 12 / 2 / 3 o'clock`)** -> **Peripheral HUD + `>= 32°` off-FOV edge chevrons**.

### 3. PICO OS 6 Multi-Window Cloud Crystal UX & Controller Craft
- **Three Focused Spatial Views (`<= 3` leading rail items)**:
  1. **Spatial MR (`空间字幕`)**: Speaker-anchored Cloud Crystal bilingual cards, docked **Self** lower-edge pill, 1-pinch **"钉在此处 / Pin Here"**, **"记住声音 / Remember Voice"** inline rename, Radial Seat Map, and Full Space MR `Stage` (`holovoice_mr_stage`).
  2. **Immersive Bilingual Dialogue (`剧情视图`)**: Calm bottom-arc live streaming dialogue with real-time translation, quote pinning, and toggleable Backlog.
  3. **Feishu-Style Calm Transcript (`会议纪要`)**: Ambient live HUD + searchable speaker-grouped transcript drawer, voiceprint roster, **`SRT` / `WebVTT` / `Markdown`** export, and 1-pinch detachable secondary **`HoloVoiceTranscriptWindow`** (`holovoice_transcript_window`, `960×700 dp` planar `WindowContainer`).
- **6DoF Controllers, Haptics & Compliance**: `ControllerTrackingProvider` (Trigger ray-pin, Y/B Back modal dismiss via `OnBackInvokedCallback`), HyperSense confirmation haptics (zero hover buzz), Simplified Chinese default (`values-zh-rCN/strings.xml` + `web/src/i18n.ts`) with English toggle, `>= 60 dp` hit targets, and `PXRC-Package-R1001` 3-layer `1024×1024` spatial icon (`alpha == 255` inscribed circle).

---

## Repository Structure / 仓库目录

| Path | Description / 说明 |
| --- | --- |
| [`android/`](./android) | Native PICO OS 6 Spatial Compose `6.3.4` Android app (`OnDeviceSpeechEngine`, `ClausePrefixTranslator`, `SpatialAnchorEngine`, `CameraFaceTrackSession`, `PicoSpatialTrackingBridge`, `PhoneCompanionReceiver`, `HoloVoiceAudioService`, multi-window `HoloVoiceSpatialApp`) |
| [`engine/`](./engine) | Go `1.24` real-time hub (`holovoice-daemon` `v0.2.0`, pure-Go SQLite persistence, `_holovoice._tcp` mDNS, 6-digit Bearer pairing, `/companion` zero-install web app, OpenAI Realtime GA, Doubao SAUC v3, Deepgram Nova-3, Local worker bridge, Decoupled Translator) |
| [`engine/local_asr/`](./engine/local_asr) | Production Python local ASR & 192-dim CAM++ worker (`sherpa-onnx`, `mlx-whisper`, `faster-whisper`, `whisper.cpp` over HTTP `:9489`, WS `:9490`, and UNIX socket) |
| [`web/`](./web) | WebSpatial React 2.0 + TypeScript (`@webspatial/react-sdk@2.0.0`, `zh-CN`/`en` i18n, `AudioWorklet` mic capture, Spatial MR / Dialogue / Feishu Transcript) |
| [`scripts/push-offline-models.sh`](./scripts/push-offline-models.sh) | Downloads `sherpa-onnx v2.0.3` static AAR + 5 verified GMS-free ONNX models into `~/.cache/holovoice-models/` and pushes via ADB to PICO Space Pro |
| [`docs/OFFLINE_MODELS_AND_LATENCY.md`](./docs/OFFLINE_MODELS_AND_LATENCY.md) | Verified model URLs, byte sizes, `SM8850P` RAM/thermal budgets, 4-tier latency table, `AudioSource.UNPROCESSED` fix & cranium-anchored anti-bounce math |
| [`docs/PROTOCOL_AND_PROVIDERS.md`](./docs/PROTOCOL_AND_PROVIDERS.md) | Canonical `v0.2.0` REST/WS/SSE/NDJSON schema, Bearer pairing, mDNS TXT, Phone Companion, Deepgram/OpenAI/Doubao codecs & Translator API |
| [`docs/CONTEST_SUBMISSION_KIT.md`](./docs/CONTEST_SUBMISSION_KIT.md) | PICO Vibe Lab & Space Program 2026 submission kit, `<3 min` real on-headset demo shotlist, rubric alignment & verified banner checklist |
| [`skills/holovoice/SKILL.md`](./skills/holovoice/SKILL.md) | Turnkey AI Agent Skill for 1-command model provisioning, APK build/install, Mac LAN offload, and troubleshooting |
| [`.github/workflows/ci.yml`](./.github/workflows/ci.yml) | Automated CI across Go (`-race` + cross-compile), Python `local_asr`, WebSpatial, Android APK + 16 KB ELF + `PXRC-R1001`, and Zero-Leak / Zero-Demo Audit |

---

## Quickstart / 快速开始

### 1. Provision 100% Offline AAR & Verified ONNX Models to PICO Space Pro / 一键下载并推送端侧离线模型

Large binaries (`*.aar`, `*.onnx`, `*.gguf`) are **never committed to git**. Download the verified `sherpa-onnx v2.0.3` static AAR (`38.15 MiB`) and all 5 GMS-free offline models (`~315 MiB` compressed) and push them to Space Pro over wireless (`127.0.0.1:15555`) or USB ADB:

```bash
# Download AAR into android/app/libs/ + models into ~/.cache/holovoice-models/, then push to Space Pro
./scripts/push-offline-models.sh --with-aar --serial <adb-serial>

# Or download locally only (for CI / offline prep before connecting headset)
./scripts/push-offline-models.sh --with-aar --download-only

# View optional 100% air-gapped local translator (HY-MT1.5-1.8B GGUF on 127.0.0.1:8080) instructions
./scripts/push-offline-models.sh --with-hymt-info
```

### 2. Build, Verify 16 KB ELF Alignment & Install Native Space Pro APK / 编译并安装空间应用

Requires **JDK 21** and Android SDK (`compileSdk 35`):

```bash
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --no-daemon

# Verify 16 KB (0x4000) ELF page alignment on both APKs
zipalign -c -P 16 4 app/build/outputs/apk/debug/app-debug.apk
zipalign -c -P 16 4 app/build/outputs/apk/release/app-release-unsigned.apk

# Install onto PICO Space Pro (grants runtime permissions cleanly)
adb -s <adb-serial> install -r -g app/build/outputs/apk/debug/app-debug.apk
```

> Prebuilt `app-debug.apk`, `app-release-unsigned.apk`, and `CGO_ENABLED=0` `holovoice-daemon` binaries (`darwin/arm64`, `linux/arm64`, `linux/amd64`) are published under [GitHub Releases](https://github.com/Boulea7/holovoice-xr/releases).

### 3. Optional Tier 2 & Tier 3: Mac LAN Offload + Local ASR Worker + Phone QR Companion / 启用 Mac 算力与手机伴侣麦

```bash
# Terminal 1 — Start local Python ASR + 192-dim CAM++ worker (auto-discovers ~/.cache/holovoice-models/)
cd engine/local_asr
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
python3 worker.py --backend auto --model-dir ~/.cache/holovoice-models --http-port 9489 --ws-port 9490

# Terminal 2 — Build & start Go holovoice-daemon v0.2.0 (default --provider local, mDNS _holovoice._tcp, SQLite vault)
cd engine
go build -o holovoice-daemon ./cmd/holovoice-daemon
./holovoice-daemon --provider local --listen 0.0.0.0:9488 \
  --local-asr-url ws://127.0.0.1:9490/ws/asr \
  --local-asr-http-url http://127.0.0.1:9489 \
  --translator auto --target-lang en

# Optional — Tunnel :9488 (and :8080 local translator) over wireless ADB bridge
adb -s 127.0.0.1:15555 reverse tcp:9488 tcp:9488
```

- **LAN Pairing**: Mint a single-use 6-digit pairing code on loopback (`curl -X POST http://127.0.0.1:9488/api/v1/pair/start`) and enter it on Space Pro to claim a persistent Bearer token, OR open the **Phone Companion QR Modal** on Space Pro and scan `http://<mac-lan-ip>:9488/companion?code=<6-digit>` on any phone browser to turn it into a zero-install interlocutor table mic in 3 seconds.

### 4. Optional Tier 4: Cloud ASR & Translation Providers (Environment Variables Only) / 云端实时配置

All credentials are read strictly from environment variables (or private device storage on Android) and are **never hardcoded or exposed over HTTP**:

```bash
# OpenAI Realtime GA (gpt-4o-transcribe / gpt-4o-mini-transcribe / gpt-realtime)
export OPENAI_API_KEY="your-openai-key"
export OPENAI_TRANSCRIBE_MODEL="gpt-4o-transcribe"
./holovoice-daemon --provider openai --listen :9488

# ByteDance Volcengine Doubao SAUC v3
export DOUBAO_API_KEY="your-doubao-api-key"          # or DOUBAO_APP_KEY + DOUBAO_ACCESS_KEY
export DOUBAO_RESOURCE_ID="volc.seedasr.sauc.duration"
./holovoice-daemon --provider doubao --listen :9488

# Deepgram Nova-3 Streaming Multilingual + Diarization
export DEEPGRAM_API_KEY="your-deepgram-key"
export DEEPGRAM_MODEL="nova-3"
./holovoice-daemon --provider deepgram --listen :9488

# Decoupled Real-Time Translator (works across ALL ASR providers)
export HOLOVOICE_TRANSLATOR="local"                  # auto | local | ollama | mlx | openai | doubao | deepl | none
export HOLOVOICE_TRANSLATE_URL="http://127.0.0.1:8080/v1/chat/completions"
export HOLOVOICE_TRANSLATE_MODEL="HY-MT1.5-1.8B"
```

### 5. WebSpatial React 2.0 Client & Companion `spacepro` CLI / 网页空间端与命令行

```bash
# Run WebSpatial React 2.0 client locally against holovoice-daemon (:9488)
cd web && npm ci && npm run dev   # http://127.0.0.1:5176

# Or manage via pico-space-pro-kit super-CLI
spacepro captions run --provider local
spacepro captions speakers --json
spacepro captions enroll --name "Me" --capture-mic --duration 3s
spacepro offline tunnel --profile holovoice
```

### 6. Run Full Test Suite & Zero-Leak Audit / 全量测试与安全审计

```bash
cd engine && go vet ./... && go test -race -count=1 ./...
cd engine/local_asr && python3 -B -m py_compile diarizer.py worker.py tests/test_worker.py && python3 -B -m unittest discover -s tests -v
cd web && npm run typecheck && npm test && npm run build
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug --no-daemon
make audit
```

---

## Companion Ecosystem / 关联开源生态

- **[`Boulea7/pico-space-pro-kit`](https://github.com/Boulea7/pico-space-pro-kit)** — `spacepro` Go Super-CLI & MCP server (`doctor`, `wireless`, `offline`, `xr`, `captions`, `mac audio-guard`), `tools/spatial-lint`, and PICO Space Pro `SM8850P` engineering guides.
- **[`Boulea7/netsight-mr`](https://github.com/Boulea7/netsight-mr)** — Kiroshi / ctOS Spatial MR Network & Smart-Home CyberDeck for PICO Space Pro.
- **[`Boulea7/gazedrop-xr`](https://github.com/Boulea7/gazedrop-xr)** — Eye-Lock Peer Discovery, X25519 Cyber-Sigil AirDrop & Agent Context Telepathy for PICO Space Pro.

---

## License / 开源协议

Released under the [MIT License](./LICENSE).
