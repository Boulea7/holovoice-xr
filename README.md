# HoloVoice XR

**Spatial Per-Speaker Live Subtitles, Galgame MR Captions & Real-Time Diarization for PICO Space Pro (PICO OS 6 & WebSpatial 2.0)**  
**面向 PICO Space Pro 的空间分人实时字幕、Galgame 视觉小说 MR 对话框与说话人声纹分离系统**

[![License: MIT](https://img.shields.io/badge/License-MIT-38BDF8.svg)](./LICENSE)
[![PICO OS 6](https://img.shields.io/badge/PICO%20OS%206-Spatial%20Compose%206.3.4-A78BFA.svg)](./android/vibelab.yaml)
[![WebSpatial 2.0](https://img.shields.io/badge/WebSpatial%202.0-React%2019-34D399.svg)](./web/package.json)
[![Go Daemon](https://img.shields.io/badge/Go-1.24%20Daemon-00ADD8.svg)](./engine/go.mod)
[![16KB ELF Aligned](https://img.shields.io/badge/Android%2016-16KB%20ELF%20Ready-F472B6.svg)](./android/app/build.gradle.kts)

HoloVoice XR turns live face-to-face conversations, bilingual meetings, and noisy rooms into calm, spatially anchored **Cloud Crystal** subtitles on **PICO Space Pro**. Instead of a cramped 2D ticker glued to your view, each speaker's words float gently in 3D space right beneath them—powered by a zero-dependency Go real-time hub (`holovoice-daemon`), online voiceprint diarization (`sherpa-onnx` CAM++ / spectral embeddings + 3s Self enrollment), and interchangeable **OpenAI Realtime GA**, **Volcengine Doubao SAUC v3**, **Local `sherpa-onnx` / `whisper.cpp`**, and **Built-in Demo** backends.

HoloVoice XR 将现实交流与双语会议转化为 PICO OS 6 上通透优雅的 **Cloud Crystal** 空间字幕：每位说话人的实时识别与翻译卡片直接悬浮在其空间锚点下方，支持 **空间分人 MR 模式**、**Galgame 视觉小说 MR 模式** 与 **飞书风格冷静字幕 & 说话人分组记录抽屉**，内置零密钥开箱演示模拟器与跨平台原生/WebSpatial 双端体验。

---

## Architecture / 系统架构

```mermaid
flowchart LR
    subgraph Audio["Audio & Spatial Input / 音频与空间输入"]
        MIC["Headset Mic / Dual-TX USB Stereo"]
        FACE["WorldAnchor + SpatialML FaceBox"]
    end

    subgraph Daemon["holovoice-daemon (Go, :9488)"]
        WSIN["WS /ws/captions & PCM16 Resampler"]
        DIAR["Online Diarizer (3s Self + Cosine + 400ms Hysteresis)"]
        HUB["Caption Hub (REST + WS + SSE + --ndjson)"]
        WSIN --> DIAR --> HUB
    end

    subgraph Providers["Pluggable ASR Backends / 可插拔语音识别引擎"]
        DEMO["Built-in Demo Simulator (ZH/EN/JA)"]
        OAI["OpenAI Realtime GA (gpt-4o-transcribe / gpt-realtime)"]
        DOU["Doubao SAUC v3 (Volcengine BigModel Binary WS)"]
        LOC["Local Worker (sherpa-onnx SenseVoice + CAM++ / whisper.cpp)"]
    end

    subgraph Clients["Spatial XR & CLI Clients / 空间客户端"]
        AND["Native PICO OS 6 Spatial Compose APK (Multi-Window + Stage)"]
        WEB["WebSpatial React 2.0 App (Reality + Detached Scene)"]
        CLI["spacepro captions CLI (pico-space-pro-kit)"]
    end

    MIC --> WSIN
    FACE --> DIAR
    WSIN <--> DEMO
    WSIN <--> OAI
    WSIN <--> DOU
    WSIN <--> LOC
    HUB --> AND
    HUB --> WEB
    HUB --> CLI
```

---

## Key Features / 核心特性

### 1. Three Flagship Spatial Modes / 三种空间字幕模式
- **Spatial Per-Speaker MR Mode / 空间分人 MR 模式**: Anchors translucent Cloud Crystal caption pills `0.35 m` below each speaker with yaw-only billboarding, EMA (`α = 0.15`) + `8 cm` deadband smoothing, 1-pinch `WorldAnchor` pinning, optional Camera/SpatialML face-box tracking, docked compact **Self** pill, and `>= 32°` off-FOV edge chevrons (`Mina · 46° →`) for 1-tap turn focus.
- **Galgame Visual-Novel MR Mode / Galgame 视觉小说 MR 模式**: Translucent bottom-arc dialogue frame with glowing radial speaker crest, emotion & confidence pills, streaming typewriter flow, interactive quick-reply memory chips, and non-occluding Scene Backlog.
- **Feishu Calm Live-Captions & Transcript Drawer / 飞书风格冷静字幕与会议记录抽屉**: Minimal ambient caption HUD + collapsible, searchable speaker-grouped transcript drawer with Self/Interlocutor filters, 1-click inline speaker rename, detached multi-window popout (`WindowContainer` / WebSpatial `initScene`), and SRT / WebVTT / Markdown export.

### 2. Multi-Backend Real-Time ASR + Self-vs-Other Diarization / 多引擎与声纹分离
- **Built-in Zero-Key Demo Simulator (`--provider demo`)**: Streams progressive partial -> final bilingual (ZH/EN/JA) turns across `Me`, `Alice`, `Kenji`, and `Mina` so judges, emulator sessions, and browser previews experience the full spatial workflow in `< 10s`.
- **OpenAI Realtime GA (`--provider openai`)**: `wss://api.openai.com/v1/realtime?intent=transcription` (`gpt-4o-transcribe`, `gpt-4o-mini-transcribe`, `gpt-live-transcribe` client-VAD commit, `gpt-realtime` live translation) plus `OPENAI_REALTIME_BASE_URL` support for self-hosted `speaches`.
- **Volcengine Doubao SAUC v3 (`--provider doubao`)**: Full 4-byte Big-Endian binary framing codec, gzip inflation, `X-Api-Key` or `X-Api-App-Key`/`X-Api-Access-Key` auth headers, `volc.seedasr.sauc.duration` streaming, and opt-in `volc.speech.dialog` Copilot mode.
- **Local Open-Source Stack (`--provider local`, `engine/local_asr/`)**: Python worker bridging `sherpa-onnx >= 1.12.10` (`SenseVoiceSmall` / `Paraformer` + `Silero VAD v5` + `3D-Speaker CAM++` / `WeSpeaker`), `faster-whisper`, or `whisper.cpp` `/inference` over WebSocket, UNIX domain socket, or HTTP.
- **3-Second "Register My Voice" + Dual-TX Stereo Split**: Binds `"Me"` voiceprint centroid with near-field energy bias, `400 ms` anti-flicker hysteresis, and optional `?channels=2` stereo L/R hardware split.

### 3. PICO Space Pro Craft & Ergonomics / PICO Space Pro 工艺与交互规范
- **Cloud Crystal Ergonomics (`CE-001`–`CE-016` verified)**: Single-layer translucent glass (`baseplate_visibility: "hidden"`), collapsed leading vertical rail (`<= 3` views) + single bottom pill ornament, `>= 60 dp/px` hit targets, `>= 16 dp/px` gaps (`>= 24 dp/px` destructive separation), `>= 17 dp/px` Medium+ text, zero `autoFocus` keyboard traps, and zero hover-only noise.
- **PICO OS 6 Binary Compliance**: Native `arm64-v8a` APK built on AGP `8.13.2` + Kotlin `2.1.20` + PICO Spatial BOM `6.3.4`, verified **`16 KB (0x4000)` ELF alignment** (`zipalign -c -P 16 4`), and **`PXRC-Package-R1001`** 3-layer `1024x1024` 3D icon with 100% opaque inscribed circle (`alpha == 255`).

---

## Repository Structure / 目录结构

| Path | Description |
| --- | --- |
| [`engine/`](./engine) | Go real-time hub, online speaker diarizer, REST/WS/SSE/NDJSON API (`holovoice-daemon`), OpenAI Realtime GA, Doubao SAUC v3, and Demo simulator |
| [`engine/local_asr/`](./engine/local_asr) | Local Python worker for `sherpa-onnx` (`SenseVoiceSmall` + `Silero VAD` + `3D-Speaker CAM++`), `faster-whisper`, and `whisper.cpp` |
| [`android/`](./android) | Native PICO OS 6 Spatial Compose `6.3.4` Android app (Multi-window + Full MR `Stage`, `WorldAnchor`, `AudioRecord` PCM16 streamer, `PXRC-R1001` 3D icon, `vibelab.yaml`) |
| [`web/`](./web) | WebSpatial React 2.0 + TypeScript client (`@webspatial/react-sdk@2.0.0`, `<Reality>` speaker beacons, detached transcript scene, `AudioWorklet` mic capture, Playwright demo script) |
| [`docs/PROTOCOL_AND_PROVIDERS.md`](./docs/PROTOCOL_AND_PROVIDERS.md) | Complete REST/WS/SSE/NDJSON schema, Volcengine binary framing, OpenAI GA notes, and spatial ergonomics spec |
| [`Makefile`](./Makefile) | Unified `test`, `build`, `demo`, `lint-spatial`, and `audit` targets |
| [`.github/workflows/ci.yml`](./.github/workflows/ci.yml) | Automated CI across Go, Python, WebSpatial, Android APK/16KB-ELF/PXRC icon, and Zero-Leak Audit |

---

## Quickstart / 快速开始

### 1. Instant Zero-Key Full-Stack Demo / 零密钥一键体验
Boot `holovoice-daemon --provider demo` (`:9488`) alongside the WebSpatial React 2.0 preview (`:4176`):
```bash
make demo
# Open http://127.0.0.1:4176 in a browser or PICO WebSpatial emulator
```
Or stream headless NDJSON captions directly in your terminal:
```bash
make demo-ndjson
```

### 2. Run All Tests, Spatial Lint & Security Audit / 全量测试与合规校验
```bash
make test          # Go (-race), Python local_asr, Web Vitest + tsc, Android JVM unit tests + lintDebug
make build         # Cross-compile holovoice-daemon + build Web bundle + assembleDebug & assembleRelease APKs
make lint-spatial  # Run pico-space-pro-kit/tools/spatial-lint across web/ and android/
make audit         # Strict zero-leak check across all repository files
```

### 3. Native PICO Space Pro APK / 安装原生 Android 空间应用
```bash
export JAVA_HOME="$HOME/.local/share/mise/installs/java/temurin-21.0.13.1+2.0.LTS"
export ANDROID_HOME="$HOME/Library/Android/sdk"
cd android && ./gradlew assembleDebug assembleRelease --no-daemon

# Install on PICO Space Pro via ADB
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```
> Prebuilt `app-debug.apk`, `app-release-unsigned.apk`, and cross-compiled `holovoice-daemon` binaries (`darwin/arm64`, `linux/arm64`, `linux/amd64`) are published under [GitHub Releases](https://github.com/Boulea7/holovoice-xr/releases).

### 4. Cloud ASR Providers (Environment Variables Only) / 云端语音识别配置
All API keys are supplied strictly via environment variables (never hardcoded):
```bash
# OpenAI Realtime GA
export OPENAI_API_KEY="your-openai-key"
export OPENAI_TRANSCRIBE_MODEL="gpt-4o-transcribe"   # or gpt-4o-mini-transcribe / gpt-realtime
./holovoice-daemon --provider openai --listen :9488

# ByteDance Volcengine Doubao SAUC v3
export DOUBAO_API_KEY="your-doubao-api-key"          # or DOUBAO_APP_KEY + DOUBAO_ACCESS_KEY
export DOUBAO_RESOURCE_ID="volc.seedasr.sauc.duration"
./holovoice-daemon --provider doubao --listen :9488
```

### 5. Local `sherpa-onnx` + CAM++ Worker / 本地开源小模型部署
```bash
cd engine/local_asr
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
python3 worker.py --backend sherpa \
  --sensevoice-model /path/to/model.int8.onnx \
  --tokens /path/to/tokens.txt \
  --vad-model /path/to/silero_vad.onnx \
  --speaker-model /path/to/3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx \
  --ws-port 9490

# Connect holovoice-daemon to the local worker
holovoice-daemon --provider local --local-asr-url ws://127.0.0.1:9490/ws/asr
```

### 6. Companion `spacepro` Super-CLI (`pico-space-pro-kit`)
```bash
spacepro captions run --provider demo
spacepro captions speakers --json
spacepro captions enroll --name "Me" --duration 3s
```

---

## Companion Projects / 关联开源项目

- **[`Boulea7/pico-space-pro-kit`](https://github.com/Boulea7/pico-space-pro-kit)** — `spacepro` Go Super-CLI (`doctor`, `wireless`, `xr`, `cast`, `gaming`, `mac`, `captions`, `mcp serve`), `tools/spatial-lint` (`CE-001`–`CE-016` + `16KB ELF` + `PXRC-R1001`), and PICO OS 6 engineering guides.
- **[`Boulea7/netsight-mr`](https://github.com/Boulea7/netsight-mr)** — Spatial Mixed Reality Device Profiler & Quick-Action HUD (`AGSL` cyber-optics shaders, Bézier data tethers, live MJPEG feeds, Tiered RAM Signal Deck).

---

## License / 开源协议

Released under the [MIT License](./LICENSE).
