# HoloVoice XR

面向 PICO Space Pro 的实时语音字幕。安装识别模型后可以离线转写。翻译、说话人区分和空间定位各有独立的运行条件。

Live speech captions for PICO Space Pro. Speech recognition runs on the headset with locally installed models. Translation uses a separately configured service.

[![License: MIT](https://img.shields.io/badge/License-MIT-38BDF8.svg)](./LICENSE)
[![On-Device ARM64](https://img.shields.io/badge/On--Device-sherpa--onnx%20v2.0.3%20(SIGILL--Safe)-10B981.svg)](./docs/OFFLINE_MODELS_AND_LATENCY.md)
[![PICO OS 6](https://img.shields.io/badge/PICO%20OS%206-Spatial%20Compose%206.3.4-A78BFA.svg)](./android/app/build.gradle.kts)
[![WebSpatial 2.0](https://img.shields.io/badge/WebSpatial%202.0-React%2019-34D399.svg)](./web/package.json)
[![Go Daemon](https://img.shields.io/badge/Go%201.24-Daemon%20v0.2.0-00ADD8.svg)](./engine/go.mod)
[![16KB ELF Aligned](https://img.shields.io/badge/Android%2016-16KB%20ELF%20%2B%20PXRC--R1001-F472B6.svg)](./.github/workflows/ci.yml)
[![PICO Space Program 2026](https://img.shields.io/badge/PICO%20Space%20Program-2026%20Ready-EC4899.svg)](./docs/CONTEST_SUBMISSION_KIT.md)

---

## Overview / 项目简介

在头显打开「字幕」，选择「开始字幕」，按提示允许麦克风。首次读到音频后会显示「正在聆听」。暂停会关闭麦克风输入。可在「选项 → 语音与翻译」更换识别来源与目标语言。

| 功能 | 运行条件 |
| --- | --- |
| 离线转写 | 头显已安装 VAD 与兼容的 X-ASR 或 SenseVoice 识别模型，且原生引擎加载成功。要识别不同说话人的声纹，还需 CAM++ 模型。 |
| 翻译 | 需要可用的翻译服务与对应模型。断网翻译需要在头显另行运行本地模型服务。使用 Mac 上的 Ollama 或 MLX 需要局域网，云服务需要联网和自己的凭据。 |
| 说话人位置 | 全空间视图根据已取得的方位投影当前发言者的字幕。自动定位依赖相机权限、可用的人脸检测结果和有效的追踪数据，也可使用手动定位。多人连续交谈时的定位精度需要实机测量。 |
| 手机麦克风 | 手机浏览器需要可访问、受信任的 HTTPS 伴侣页面。原生客户端可连接头显的 WebSocket 接收器。 |

The headset can also send speech to a paired Mac or a configured cloud recognizer. Use Options to select the source, languages and caption placement. Model availability, incoming audio, recognition results and translations are reported separately.

---

## Visuals / 界面与素材

The current interface uses the light Cloud Crystal language: white-glass surfaces, a dark primary button and restrained rims. The start screen below is the current light-theme Captions tab (empty state); the phone companion is the qualified 390 px light pairing page.

当前界面采用浅色 Cloud Crystal 视觉语言：白玻璃表面、深色主钮与克制描边。下图为当前浅色主题「字幕」起点屏空态；手机伴侣为已隔离验收的 390px 浅色配对页。

<p align="center">
  <img src="./docs/media/caption-controls-headset.png" alt="HoloVoice XR current light Cloud Crystal start screen with the Start captions button" width="100%" />
</p>

| Current light start screen (`实时字幕 / Start captions`) | Phone companion pairing (`手机麦克风`, 390 px) |
| :---: | :---: |
| ![HoloVoice XR light start screen](./docs/media/caption-controls-headset.png) | ![HoloVoice XR light phone companion pairing page](./docs/media/phone-companion-pairing.png) |

The store detail set — six `2560×1440` images covering pairing, multi-speaker anchoring, bilingual galgame dialogue, export, offline readiness and settings, plus the four category shots — is specified in [`store/ASSET_MANIFEST.md`](./store/ASSET_MANIFEST.md) with a dimension/count validator (`python3 store/validate_store.py --strict`). The final real-headset captures are produced in the T06 on-device acceptance window and are marked **真机待验 / device-pending** in the manifest; until then the slots stay `pending` and no staged mock is presented as a real capture.

商店详情图组（6 张 2560×1440：配对、分人锚定、双语 galgame、导出、离线就绪、设置）与四类截图的规格、拍摄流程和尺寸/数量校验见 [`store/ASSET_MANIFEST.md`](./store/ASSET_MANIFEST.md)（`python3 store/validate_store.py --strict`）。最终真机画面在 T06 真机验收窗口拍摄，清单中标记为「真机待验」；在此之前槽位保持 `pending`，不以摆拍 mock 冒充真机证据。

**Legacy v0.2.0 captures.** The earlier dark dense-panel captures (first-screen WebP preview, HUD poster, pairing-QR modal and the two Vibe Lab banners) are archived under [`docs/media/archive/`](./docs/media/archive/README.md) and [`android/assets/archive/`](./android/assets/archive/). The full `1920×1080 @ 30fps` showcase video (`holovoice-xr-showcase.mp4`), prebuilt APKs and daemon binaries remain attached to [**GitHub Release `v0.2.0`**](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0). All legacy captures were privacy-scrubbed (pairing QR, temporary LAN address and six-digit code blurred).

**v0.2.0 历史画面。** 早期深色密集面板素材（首屏 WebP 预览、HUD 海报、配对 QR 弹窗与两张 Vibe Lab 横幅）已归档至 [`docs/media/archive/`](./docs/media/archive/README.md) 与 [`android/assets/archive/`](./android/assets/archive/)。完整 `1920×1080 @ 30fps` 展示视频、预编译 APK 与守护二进制仍附在 [**GitHub Release `v0.2.0`**](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0)。所有历史画面均已脱敏（配对 QR、临时局域网地址与六位码模糊）。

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

> With automatic fallback enabled and the offline engine ready, the controller can replay its short PCM buffer after a connection loss. Longer gaps can still interrupt an utterance.

---

## Core Engineering Highlights / 核心工程特性

### 1. Android 16 `SM8850P` `SIGILL`-Safe Offline Speech & Unified 192-dim CAM++
- **Pinned `sherpa-onnx v2.0.3` Static AAR**: Bundles ONNX Runtime `>= 1.24.4` to eliminate the Android 16 + Snapdragon 8 Elite `SIGILL` crash (`k2-fsa/sherpa-onnx#3490`), compiled for `arm64-v8a` only with `jniLibs.useLegacyPackaging = false` and verified `16 KB (0x4000)` ELF `PT_LOAD` page alignment.
- **No Headset Beamforming Cancellation (`AudioSource.UNPROCESSED`)**: Standard `VOICE_COMMUNICATION` aggressively cancels voices standing in front of the wearer. HoloVoice defaults to `MediaRecorder.AudioSource.UNPROCESSED` with automatic fallback (`UNPROCESSED` -> `CAMCORDER` -> `MIC`) inside Android 16's `FOREGROUND_SERVICE_MICROPHONE` (`HoloVoiceAudioService`).
- **True VAD-Gated 2.5s Voiceprint Enrollment**: Captures `>= 2500 ms` of real VAD-confirmed speech (`rms >= 0.015`), computes a 3-window L2-normalized **192-dim CAM++** centroid, persists it offline (`filesDir/holovoice_voiceprints.json` on Space Pro & SQLite `~/.local/share/holovoice/holovoice.db` on Mac), and applies a `>= 1.0 s` clean-speech cluster gate + `400 ms` anti-flicker hysteresis to stop short-utterance `Speaker N` thrashing.
- Full model URLs, verified byte sizes, RAM/thermal budgets (`~4.25 GB` Shared Space `MemAvailable` discipline), and latency benchmarks live in [**`docs/OFFLINE_MODELS_AND_LATENCY.md`**](./docs/OFFLINE_MODELS_AND_LATENCY.md).

### 2. Caption placement

The camera path estimates face position from Camera2 results and correlates mouth motion with voice activity when landmarks are available. Projection uses head pose and the selected speaker position. In Full Space the active speaker gets a projected caption card. Users can pin a direction, assign a seat or select a fixed lower HUD. Accuracy depends on the information exposed by the device and lighting.

### 3. Headset controls

The top control switches between captions, dialogue and transcript. Options contains speech and translation settings, voice enrollment, phone input, a detached transcript, and the full-space view. The transcript can be searched and exported as SRT, WebVTT or Markdown. The interface follows the system language with Chinese and English resources.

### 4. Launcher artwork

The native launcher uses the blue rings, three sound bars and white caption bubble first shipped in v0.1.0 and featured on the v0.2.0 release banner (the legacy dark composite is archived at [`android/assets/archive/banner-square-v0.2.0-dark-1024x1024.png`](./android/assets/archive/banner-square-v0.2.0-dark-1024x1024.png); a vector brand redo with denser icon densities is planned). Android builds the adaptive icon from the same three PICO layers. The WebSpatial client uses its original four-color sound bars for the browser tab and installed web app. [Original artwork](https://github.com/Boulea7/holovoice-xr/tree/499b48273fd64f465167aead9047a312deada113/android/app/src/main/res/drawable) · [Web icon](./web/public/favicon.svg)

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
| [`docs/PRIVACY.md`](./docs/PRIVACY.md) | Bilingual privacy policy draft: data categories, microphone/camera/spatial permissions, on-device/LAN/cloud paths, voiceprint review & deletion, model licenses, export and cleanup |
| [`store/`](./store/README.md) | Bilingual PICO store listing drafts (`listing.zh-CN.md` / `listing.en.md`), privacy hosting guide, and the T08 asset manifest with the 2560×1440 detail-image checklist and validator |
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

For offline translation, run the following from the repository root. In the headset app, select **本地模型**, choose `HY-MT1.5-1.8B`, and use `http://127.0.0.1:8080/v1/chat/completions`. Tencent’s license for this model excludes the European Union, the United Kingdom, and South Korea. A fresh installation asks you to review the license and confirm your use is eligible before downloading. [Pinned Tencent HY Community License](https://huggingface.co/tencent/HY-MT1.5-1.8B-GGUF/blob/265b2e615a7dc9b06c435dc878829ad99a512ba2/License.txt)

```sh
python3 scripts/spacepro-offline-translator.py setup
python3 scripts/spacepro-offline-translator.py start
python3 scripts/spacepro-offline-translator.py status
```

首次安装可在确认时取消。已阅读许可并确认适用的自动化部署可使用 `setup --accept-model-license`。已有安装的校验、启动和停止可直接执行。只有首次下载需要联网，模型在头显运行。多台 ADB 设备在线时在命令末尾加 `--serial <设备序列号>`。完成后运行 `python3 scripts/spacepro-offline-translator.py stop` 释放内存，头显重启后可再次运行 `start`。详见[按需翻译工具](./scripts/spacepro-offline-translator.py)。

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

- **LAN pairing.** Request a one-time code on the computer. Open the paired computer’s `/companion` page on the phone and enter the code, or scan the pairing QR on the headset. The page enables audio only after the speech engine accepts the pairing. You can pair and read subtitles over plain LAN HTTP. To use a phone microphone, open the same page through an existing HTTPS address trusted by that phone, then allow microphone access in the browser. For testing on the computer that runs the daemon, `http://127.0.0.1:9488/companion` works in a microphone-capable browser. A headset using ADB reverse at a loopback address can reach the Mac engine, but it needs a phone-reachable HTTPS address in Speech and translation to offer a browser-microphone QR.
- **手机端。** 局域网 HTTP 地址可用于配对、阅读字幕。手机收音需使用手机信任的 HTTPS 地址，点「开始收音」后允许浏览器使用麦克风。若之前已拒绝，可在该网站的浏览器权限设置中开启。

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
spacepro captions enroll --name "Me" --capture-mic --duration-ms 3000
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
- **[`Boulea7/netsight-mr`](https://github.com/Boulea7/netsight-mr)** — Cyber Optics / Metro Frost Spatial MR Network & Smart-Home Deck for PICO Space Pro.
- **[`Boulea7/gazedrop-xr`](https://github.com/Boulea7/gazedrop-xr)** — Eye-Lock Peer Discovery, X25519 Cyber-Sigil AirDrop & Agent Context Telepathy for PICO Space Pro.

---

## Privacy / 隐私政策

HoloVoice XR is privacy-first by design: the default on-device tier processes audio, captions and 192-dim CAM++ voiceprints entirely on the headset; there is no account, no analytics or advertising SDK, and `android:allowBackup="false"`. Camera frames are used only for local face tracking and are never saved or uploaded. The optional Mac LAN daemon stores transcripts and voiceprints in the user's own SQLite database; cloud providers are contacted only when you configure your own keys.

HoloVoice XR 以隐私优先为设计原则：默认端侧路径下，音频、字幕与 192 维 CAM++ 声纹全部在头显本地处理；无账号、无分析或广告 SDK，`android:allowBackup="false"`。相机帧仅用于本地人脸追踪，不保存、不上传。可选的 Mac 局域网守护把字幕与声纹保存在用户自己的 SQLite 数据库中；只有在你主动配置密钥时才会联系第三方云服务商。

- Bilingual privacy policy (draft for operator review, placeholders to be finalized before store submission): [`docs/PRIVACY.md`](./docs/PRIVACY.md) · 中英双语隐私政策草案（占位符待运营主体定稿）
- Bilingual PICO store field drafts and hosting guide: [`store/`](./store/README.md) · 中英商店字段草案与隐私政策托管说明
- The hosted privacy URL (operator-published) will be linked here and in the store listings. / 隐私政策托管 URL 由运营主体发布后回填到本节与商店字段。

---

## License / 开源协议

Released under the [MIT License](./LICENSE).
