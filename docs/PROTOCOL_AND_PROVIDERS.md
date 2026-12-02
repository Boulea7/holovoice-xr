# HoloVoice XR — Wire Protocol, ASR Providers & Spatial UX Specification

This document specifies the canonical **v1 wire contract** (`:9488`), cloud & local ASR provider adapters, online speaker diarization pipeline, and **Feishu-inspired PICO OS 6 Cloud Crystal spatial UX** implemented across `engine/`, `android/`, and `web/`.

---

## 1. Canonical Wire Protocol (`v0.1.0`, Default `:9488`)

All three surfaces—the Go daemon (`holovoice-daemon`), the WebSpatial React 2.0 client (`web/`), the native PICO OS 6 Spatial Compose APK (`android/`), and `spacepro captions` in `pico-space-pro-kit`—share one unified JSON/WebSocket/SSE/NDJSON schema.

### 1.1 REST Endpoints

| Endpoint | Method | Purpose | Notes |
| --- | --- | --- | --- |
| `/api/v1/health` | `GET` | Daemon status, active provider, speaker/segment counts | Exposes `providers_ready` and `providers_available` booleans only (never secrets) |
| `/api/v1/config` | `GET`, `PATCH` | Read or live-switch `provider`, `target_lang`, `bilingual`, `vad_mode`, `sample_rate_hz` | Hot-swaps provider without dropping connected WS/SSE clients |
| `/api/v1/speakers` | `GET` | List tracked speakers (`Speaker[]`) with 3D anchors | Includes seeded `me`, `alice`, `kenji`, `mina` in `demo` mode |
| `/api/v1/speakers/enroll` | `POST` | 3-second voiceprint enrollment (`speaker_id`, `name`, `role`, `duration_ms`, `pcm_b64`, `sample_rate_hz`) | Binds `role: "self"` near-field centroid or named interlocutor |
| `/api/v1/speakers/:id` | `GET`, `PATCH` | Fetch, rename, recolor, or merge (`merge_into`) a speaker | Reattributes existing transcript segments & broadcasts `speaker.updated` |
| `/api/v1/speakers/:id/merge` | `POST` | Merge `:id` into `{ "target_id": "..." }` | Combines speaker clusters retroactively |
| `/api/v1/speakers/:id/anchor` | `POST` | Bind/pin 3D room anchor (`azimuth_deg`, `elevation_deg`, `distance_m`, `pinned`, `x`, `y`, `z`) | Applies EMA (`alpha = 0.15`) + `8 cm` deadband smoothing |
| `/api/v1/transcript` | `GET`, `DELETE` | Search (`speaker_id`, `q`, `self_only`, `finals_only`) or clear transcript | Export via `format=json \| srt \| vtt \| md` |
| `/api/v1/events` | `GET` | Server-Sent Events (SSE) mirror of the live caption stream | Immediate `snapshot` event + `20s` keepalives |

### 1.2 WebSocket Stream (`WS /ws/captions`)

Query parameters:
- `?channels=2` — treats incoming binary frames as interleaved stereo PCM16 LE and splits into `"left"` / `"right"` channel hints for dual-TX wireless mic setups.

**Client -> Server frames:**
- **Binary frame**: Raw signed 16-bit little-endian PCM audio (`16000 Hz` or `24000 Hz`, mono or stereo).
- **Text JSON frames**:
  - `{"type": "ping"}`
  - `{"type": "audio.chunk", "pcm_b64": "...", "sample_rate_hz": 16000, "channel_hint": "left"}`
  - `{"type": "provider.select", "provider": "demo|openai|doubao|local", "target_lang": "en", "bilingual": true, "vad_mode": "semantic_vad"}`
  - `{"type": "speaker.anchor", "speaker_id": "alice", "azimuth_deg": -26, "elevation_deg": -8, "distance_m": 1.65, "pinned": true}`
  - `{"type": "speaker.rename", "speaker_id": "alice", "name": "Alice Lin"}`
  - `{"type": "speaker.merge", "source_id": "spk_2", "target_id": "alice"}`
  - `{"type": "speaker.enroll", "speaker_id": "me", "name": "Me", "role": "self", "duration_ms": 3000, "pcm_b64": "..."}`

**Server -> Client / `--ndjson` / SSE shared event envelope:**
```json
{
  "type": "caption.partial | caption.final | snapshot | speaker.updated | provider.status | pong | error",
  "ts_ms": 1764720000000,
  "segment": {
    "id": "seg-12",
    "utterance_id": "utt-12",
    "speaker_id": "alice",
    "speaker_name": "Alice",
    "is_self": false,
    "text": "Let's anchor this card right below the speaker.",
    "translation": "我们把字幕卡片锚定在说话人正下方。",
    "lang": "en",
    "target_lang": "zh",
    "is_final": true,
    "confidence": 0.96,
    "emotion": "focused",
    "start_ms": 1764719998200,
    "end_ms": 1764720000000,
    "anchor": {
      "azimuth_deg": -26.0,
      "elevation_deg": -8.0,
      "distance_m": 1.65,
      "pinned": true,
      "x": -0.716,
      "y": -0.23,
      "z": -1.469
    }
  }
}
```

Headless CLI streaming uses the exact same JSON line envelope:
```bash
holovoice-daemon --provider demo --ndjson --no-http
```

---

## 2. ASR Provider Adapters

All cloud secrets are read strictly from environment variables (or private user device storage on Android). **Zero credentials are hardcoded or returned over HTTP.**

### 2.1 OpenAI Realtime GA Transcription & Live Translation (`engine/internal/providers/openai.go`)

| Parameter | Default / Behavior | Env Var |
| --- | --- | --- |
| Base WebSocket URL | `wss://api.openai.com/v1/realtime` | `OPENAI_REALTIME_BASE_URL` / `OPENAI_REALTIME_URL` |
| API Key | Required for cloud endpoint (optional on `127.0.0.1` / `localhost` for `speaches`) | `OPENAI_API_KEY` |
| Model | `gpt-4o-transcribe` (`gpt-4o-mini-transcribe`, `gpt-live-transcribe`, `gpt-realtime`) | `OPENAI_TRANSCRIBE_MODEL` / `OPENAI_REALTIME_MODEL` |
| Protocol | `"ga"` (omits `OpenAI-Beta` header) or `"beta"` (`OpenAI-Beta: realtime=v1`) | `OPENAI_REALTIME_PROTOCOL` |
| VAD Mode | `semantic_vad` (`server_vad`, or `client`) | `OPENAI_VAD_MODE` |
| Language Hint | Optional ISO-639-1 (`en`, `zh`, `ja`, ...) | `OPENAI_TRANSCRIBE_LANG` |

Key implementation rules verified in `openai.go`:
1. **GA WebSocket URL normalization**: Queries strip `?model=` and enforce `?intent=transcription` for transcription models (`gpt-4o-transcribe`, `gpt-4o-mini-transcribe`, `gpt-live-transcribe`). Model selection is transmitted inside the `session.update` JSON payload.
2. **Client-VAD fallback for `gpt-live-transcribe`**: Automatically sets `"turn_detection": null` and performs client-side RMS energy tracking (`-34.0 dBFS` threshold, `450 ms` silence window) to emit `input_audio_buffer.commit` frames cleanly.
3. **Resampling & Framing**: Incoming `16 kHz` PCM16 audio is automatically resampled to `24 kHz` mono PCM16 LE and sent via base64 `input_audio_buffer.append` events.
4. **Live Translation (`gpt-realtime`)**: When `model=gpt-realtime` and `bilingual=true`, `session.update` configures `type: "realtime"` with concise interpreter instructions targeting `target_lang`.
5. **Self-Hosted Compatibility**: Point `OPENAI_REALTIME_BASE_URL=ws://127.0.0.1:8000/v1/realtime` at a local `speaches` server to run the exact same adapter offline.

### 2.2 ByteDance Volcengine Doubao Real-Time SAUC v3 (`engine/internal/providers/doubao.go`)

| Parameter | Default / Behavior | Env Var |
| --- | --- | --- |
| SAUC v3 URL | `wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async` | `DOUBAO_SAUC_URL` |
| Opt-in Dialogue URL | `wss://openspeech.bytedance.com/api/v3/realtime/dialogue` | `DOUBAO_DIALOGUE_URL` |
| Unified Auth Key | `X-Api-Key` header | `DOUBAO_API_KEY` |
| App / Access Pair | `X-Api-App-Key` + `X-Api-Access-Key` headers | `DOUBAO_APP_KEY`, `DOUBAO_ACCESS_KEY` |
| Resource ID | `volc.seedasr.sauc.duration` (or `volc.speech.dialog` in opt-in Copilot dialogue mode) | `DOUBAO_RESOURCE_ID` |
| Connection Trace | Unique per-session UUID in `X-Api-Connect-Id` / `X-Api-Request-Id` | Auto-generated |

#### Volcengine 4-Byte Big-Endian Binary Header Codec

Every frame begins with a 4-byte Big-Endian header followed by optional 4-byte sequence or error code, 4-byte Big-Endian payload length, and optional gzip-compressed payload:

```text
Byte 0: [ ProtocolVersion (4b: 0x1) | HeaderSizeWords (4b: 0x1 -> 4 bytes) ]
Byte 1: [ MessageType     (4b)      | MessageFlags    (4b)                ]
Byte 2: [ Serialization   (4b)      | Compression     (4b: 0x0 none / 0x1 gzip) ]
Byte 3: [ Reserved        (8b: 0x00)                                      ]
```

- **Message Types**: `0x1` (`FullClientRequest`), `0x2` (`AudioOnlyRequest`), `0x9` (`FullServerResponse`), `0xF` (`ServerErrorResponse`).
- **Message Flags**: `0x0` (no seq), `0x1` (positive seq), `0x2` (last packet, no seq), `0x3` (last packet, negative seq).
- **Audio & Utterance Config**: Streams `16 kHz` (or `24 kHz`) PCM16 LE mono frames with `enable_nonstream: true` and `show_utterances: true`, converting Volcengine `definite: false/true` utterances into `caption.partial` and `caption.final` hub events.

### 2.3 Local Open-Source Worker (`engine/local_asr/` + `engine/internal/providers/local.go`)

Designed for privacy-first offline rooms and PICO Space Pro local networks:

- **Primary ASR + VAD + Embedding Stack (`--backend sherpa`)**:
  - **ASR**: `sherpa-onnx >= 1.12.10` (`SenseVoiceSmall` multilingual ZH/EN/JA/KO/YUE + emotion tags, or `Paraformer`).
  - **VAD**: `Silero VAD v5` (`silero_vad.onnx`).
  - **Speaker Embeddings**: `3D-Speaker CAM++` (`3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx`) or `WeSpeaker` (`wespeaker_en_voxceleb_resnet34.onnx`).
  - **Fallback**: Pure-Python 32-band Goertzel spectral voiceprint (`extract_spectral_embedding`) ensures clustering and unit tests work with zero model downloads.
- **Additional Backends**: `--backend faster-whisper` (CTranslate2) and `--backend whispercpp` (`multipart/form-data` WAV bridge to `whisper-server /inference`).
- **Transports**: WebSocket (`ws://127.0.0.1:9489/ws/asr` / `:9490`), HTTP (`POST /v1/transcribe`, `POST /v1/enroll`, `GET /health`), and UNIX domain socket (`unix:///tmp/holovoice-local-asr.sock`).
- **Android 16 Compatibility**: Packaging requires `sherpa-onnx >= v1.12.10` and `jniLibs.useLegacyPackaging = false` in Gradle to preserve `16 KB (0x4000)` ELF `PT_LOAD` alignment.

---

## 3. Online Speaker Diarization & 3D Anchor Smoothing

Implemented cleanly in both Go (`engine/internal/diarize/registry.go`) and Kotlin (`android/.../diarize/SpeakerClusteringEngine.kt`):

1. **Cosine-Similarity Registry**: Clusters speaker embeddings against active centroids (`SimilarityThreshold = 0.72`) and updates matched centroids via EMA (`CentroidEMA = 0.15`).
2. **Self-vs-Other Separation**:
   - **3-Second Voiceprint Enrollment**: Captures `"Me"` embedding (`role: "self"`).
   - **Near-Field Energy Bias**: Adds `+0.14` similarity bonus when headset mic RMS exceeds `-20.0 dBFS`, separating wearer speech from ambient room speakers.
   - **Dual-TX Stereo L/R Split**: Optional `?channels=2` mode splits dual wireless receivers into left/right channel hints before diarization.
3. **400 ms Flicker Hysteresis**: Requires a `0.12` confidence margin to flip speaker attribution inside a `400 ms` anti-flicker window, eliminating rapid caption nameplate jumping.
4. **3D Spatial Anchor Filtering**: Anchors apply yaw-only billboarding positioned at `y - 0.35 m` below speaker heads, smoothed with EMA (`alpha = 0.15`) and an `8 cm` (`0.08 m`) deadband to avoid jitter.

---

## 4. Feishu-Inspired Spatial UX & PICO OS 6 Cloud Crystal Guidelines

HoloVoice XR follows visionOS -> PICO OS 6 Cloud Crystal ergonomics (`CE-001` through `CE-016` verified by `pico-space-pro-kit/tools/spatial-lint`):

- **Three Purpose-Built Modes**:
  1. **Spatial Per-Speaker MR**: Translucent Cloud Crystal cards anchored below each active speaker (`WorldAnchor` pinch-pin + `SpatialML` face-box EMA assist), compact docked **Self** pill, and `>= 32°` off-FOV peripheral edge chevrons (`Mina · 46° ->`) for 1-tap head-yaw focus.
  2. **Galgame Visual-Novel MR**: Translucent bottom-arc narrative frame with glowing speaker crest, confidence/emotion badge, streaming typewriter flow, quick-reply choices emitting Self turns, and toggleable Scene Backlog.
  3. **Feishu Calm Live-Captions & Transcript Drawer**: Minimal distraction-free bottom HUD paired with a collapsible, searchable speaker-grouped transcript drawer (explicit-tap search with zero `autoFocus`), Self/Interlocutor filters, 1-click inline speaker rename (`CE-011`), detached multi-window support (`WindowContainer` on Android / `initScene` on WebSpatial), and SRT/WebVTT/Markdown export.
- **Ergonomic Redlines Enforced**:
  - `baseplate_visibility: "hidden"` + `world_alignment: "gravityAligned"` + `world_scaling: "dynamic"` in WebSpatial `app.webmanifest`.
  - Single-layer Cloud Crystal vibrancy (`--xr-background-material: transparent` / `translucent`) — zero stacked opaque `#fff`/`#000` window slabs (`CE-001`).
  - Collapsed leading vertical navigation rail (`<= 3` modes) + single compact bottom pill ornament — zero dual headers (`CE-004`).
  - `>= 60 dp/px` interactive hit targets, `>= 16 dp/px` standard gaps, `>= 24 dp/px` destructive confirmation spacing, `>= 17 dp/px` body Medium+ typography, zero `autoFocus` keyboard ambushes, and zero hover-only reflow/SFX.
  - Android packaging: `arm64-v8a` ABI only, `16 KB (0x4000)` ELF page alignment (`zipalign -c -P 16 4`), and `PXRC-Package-R1001` 3-layer `1024x1024` 3D icon with 100% opaque inscribed circle (`alpha == 255`).
