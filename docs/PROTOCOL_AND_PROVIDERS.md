# HoloVoice XR — Wire Protocol (`v0.2.0`), ASR Providers, Translation & Spatial UX Specification

This document specifies the canonical **`v0.2.0` wire contract** (`:9488`), LAN Bearer pairing & `_holovoice._tcp` mDNS discovery, zero-install Phone Companion (`/companion` + `/ws/companion`), real ASR & translation adapters (zero demo/mock providers), unified 192-dim CAM++ diarization, and PICO OS 6 Cloud Crystal spatial UX across `engine/`, `android/`, and `web/`.

For exact on-device ARM64 model URLs, byte sizes, `SM8850P` RAM/thermal budgets, `AudioSource.UNPROCESSED` capture, and cranium-anchored One-Euro anti-bounce math, see [`OFFLINE_MODELS_AND_LATENCY.md`](./OFFLINE_MODELS_AND_LATENCY.md).

---

## 1. Canonical Wire Protocol (`v0.2.0`, Default `:9488`)

All surfaces — the Go daemon (`holovoice-daemon`), the native PICO OS 6 Spatial Compose APK (`android/`), the WebSpatial React 2.0 client (`web/`), the zero-install mobile `/companion` web page, and `spacepro captions` (`pico-space-pro-kit`) — share one unified JSON / WebSocket / SSE / NDJSON schema.

### 1.1 Auth, LAN Pairing & mDNS Discovery

- **Auth Modes (`--auth-mode`)**:
  - `lan` *(default)*: Loopback (`127.0.0.1` / `::1`, e.g. `adb reverse` or `ssh -R`) is trusted automatically; all LAN requests require `Authorization: Bearer <token>` (or WebSocket `?token=<token>`).
  - `strict`: Enforces Bearer authentication on all connections including loopback.
  - `off`: Disables auth checks (local development/testing only).
- **6-Digit Pairing Flow**:
  1. Host calls loopback `POST /api/v1/pair/start` -> returns `{ "code": "123456", "expires_at_ms": ..., "companion_path": "/companion?code=123456" }`.
  2. Space Pro or Phone Companion calls `POST /api/v1/pair/claim` with `{ "code": "123456" }` -> exchanges the single-use code for `{ "bearer_token": "...", "ws_path": "/ws/captions", "companion_ws_path": "/ws/companion" }`.
- **SQLite Persistence (`--db`, default `~/.local/share/holovoice/holovoice.db`)**:
  - Pure-Go SQLite (`modernc.org/sqlite`, `CGO_ENABLED=0` cross-compilable) persists the pairing Bearer token, enrolled 192-dim CAM++ speaker centroids, speaker renames/aliases, and recent transcript segments across restarts.
- **mDNS Advertisement (`_holovoice._tcp`, `local.`)**:
  - Advertised automatically unless `--no-mdns` or `--no-http` is passed.
  - Non-secret TXT records consumed by Android `NsdManager` (`MdnsDaemonDiscovery.kt`):
    `v=1`, `version=0.2.0`, `ws=/ws/captions`, `phone_ws=/ws/companion`, `provider=<active>`, `auth=bearer|off`.

### 1.2 REST & Web Endpoints

| Endpoint | Method | Auth | Purpose & Contract |
| --- | --- | --- | --- |
| `/api/v1/health` | `GET` | Public (non-secret) | Returns `{ ok, version, provider, running, sample_rate_hz, ws_path: "/ws/captions", companion_ws_path: "/ws/companion", companion_web_path: "/companion", sse_path: "/api/v1/events", speakers_count, segments_count, providers_ready: { local, openai, doubao, deepgram }, providers_available, local_worker: { url, connected, backend, neural_speaker_embedder, embedding_dim: 192, setup_guide }, translator: { provider, ready, target_lang, bilingual }, auth: { mode, lan_bearer_required, loopback_trusted }, mdns: { enabled, service: "_holovoice._tcp" } }` |
| `/companion` | `GET` | Public page (claims `?code=` -> Bearer) | Serves zero-install mobile HTML5 Phone Companion app capturing 16 kHz mono PCM -> `/ws/companion?source_role=interlocutor_mic` with live bilingual subtitle mirror |
| `/api/v1/pair/start` | `POST` | Loopback | Mints a short-lived 6-digit pairing code and returns `companion_path` |
| `/api/v1/pair/claim` | `POST` | Public (single-use code) | Exchanges `{ "code": "..." }` for `{ "bearer_token": "..." }` |
| `/api/v1/config` | `GET`, `PATCH` | Bearer on LAN | Read or live-update `provider` (`local\|openai\|doubao\|deepgram`), `target_lang`, `bilingual`, `vad_mode`, `sample_rate_hz`, `translator` (`auto\|local\|ollama\|mlx\|openai\|doubao\|deepl\|none`), `translate_url`, `translate_model` |
| `/api/v1/speakers` | `GET` | Bearer on LAN | Lists tracked speakers (`Speaker[]`) with 3D anchors (starts with `"me"` only; zero hardcoded demo personas) |
| `/api/v1/speakers/enroll` | `POST` | Bearer on LAN | Unified **192-dim CAM++** enrollment: requires EITHER real non-silent PCM16 (`pcm_b64`, forwarded to `local_asr` `/v1/embed`, rejects empty/short `< 500 ms` or silent `< -55 dBFS` audio with `400`) OR pre-extracted `embedding: float[192]` from Space Pro on-device CAM++ |
| `/api/v1/speakers/:id` | `GET`, `PATCH` | Bearer on LAN | Fetch, rename, recolor, or merge (`merge_into`) a speaker; persists to SQLite, reattributes segments, and broadcasts `speaker.updated` |
| `/api/v1/speakers/:id/merge` | `POST` | Bearer on LAN | Merge `:id` into `{ "target_id": "..." }` retroactively |
| `/api/v1/speakers/:id/anchor` | `POST` | Bearer on LAN | Bind/pin 3D room anchor (`azimuth_deg`, `elevation_deg`, `distance_m`, `pinned`, `x`, `y`, `z`, `world_anchor_uuid`, `anchor_source`) |
| `/api/v1/transcript` | `GET`, `DELETE` | Bearer on LAN | Filter (`speaker_id`, `q`, `self_only`, `finals_only`) or clear transcript; export via `format=json \| srt \| vtt \| md` |
| `/api/v1/events` | `GET` | Bearer on LAN | Server-Sent Events (SSE) mirror of the live caption stream (immediate `snapshot` + `20s` keepalives) |

### 1.3 WebSocket Streams (`WS /ws/captions` & `WS /ws/companion`)

Query parameters supported on both `/ws/captions` and `/ws/companion`:
- `?channels=1|2` — `channels=2` splits interleaved dual-TX USB stereo PCM16 LE into `"left"` (wearer) and `"right"` (interlocutor) channel hints.
- `?source_role=wearer_mic|interlocutor_mic` — `/ws/companion` defaults to `interlocutor_mic`.
- `?speaker_id=<id>&speaker_name=<name>` — optional attribution hint for dedicated companion microphones.
- `?token=<bearer_token>` — Bearer authentication for LAN clients.

> **Standalone Tier 3 Direct Headset Companion**: Even without a Mac daemon, PICO Space Pro hosts a standalone RFC 6455 WebSocket receiver (`PhoneCompanionReceiver.kt`) on **`ws://<spacepro-ip>:9490/ws/companion`** accepting raw binary 16 kHz PCM16 LE or JSON `audio.chunk` frames directly into the on-device `sherpa-onnx` pipeline.

**Client -> Server frames:**
- **Binary frame**: Raw signed 16-bit little-endian PCM audio (`16000 Hz` or `24000 Hz`, mono or interleaved stereo).
- **Text JSON frames**:
  - `{"type": "ping"}`
  - `{"type": "session.hello", "client": "android_spatial|webspatial|companion", "source_role": "wearer_mic|interlocutor_mic"}`
  - `{"type": "audio.chunk", "pcm_b64": "...", "sample_rate_hz": 16000, "channel_hint": "left", "source_role": "interlocutor_mic", "speaker_id": "speaker-1", "speaker_name": "Speaker 1"}`
  - `{"type": "provider.select", "provider": "local|openai|doubao|deepgram", "target_lang": "en", "bilingual": true, "vad_mode": "semantic_vad"}`
  - `{"type": "speaker.anchor", "speaker_id": "speaker-1", "azimuth_deg": -26, "elevation_deg": -4, "distance_m": 1.65, "pinned": true}`
  - `{"type": "speaker.rename", "speaker_id": "speaker-1", "name": "Speaker 1 (Lead)"}`
  - `{"type": "speaker.merge", "source_id": "speaker-2", "target_id": "speaker-1"}`
  - `{"type": "speaker.enroll", "speaker_id": "me", "name": "Me", "role": "self", "duration_ms": 2500, "pcm_b64": "..."}` *(or `"embedding": [/* 192 floats */]`)*

**Server -> Client / `--ndjson` / SSE shared event envelope:**
```json
{
  "type": "caption.partial | caption.final | snapshot | speaker.updated | provider.status | pong | error",
  "ts_ms": 1764720000000,
  "segment": {
    "id": "seg-12",
    "utterance_id": "utt-12",
    "speaker_id": "speaker-1",
    "speaker_name": "Speaker 1",
    "is_self": false,
    "source_role": "interlocutor_mic",
    "compute_tier": "local_mac",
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
      "elevation_deg": -4.0,
      "distance_m": 1.65,
      "pinned": true,
      "x": -0.721,
      "y": -0.435,
      "z": -1.480,
      "anchor_source": "gaze_pin"
    }
  }
}
```

Headless NDJSON streaming uses the exact same JSON line envelope with real providers:
```bash
holovoice-daemon --provider local --ndjson --no-http
```

---

## 2. Real ASR Provider Adapters (Zero Demo / Zero Mock Default)

All cloud secrets are read strictly from environment variables (or private device storage on Android). **Zero credentials are hardcoded or returned over HTTP.** Legacy demo/mock providers have been completely removed and are rejected at startup.

### 2.1 Local Open-Source Worker (`--provider local`, default; `engine/local_asr/` + `engine/internal/providers/local.go`)

- **Supported Real Backends (`--backend auto|sherpa|mlx-whisper|faster-whisper|whispercpp`; `--backend mock` removed)**:
  1. **`sherpa` (preferred in `auto`)**: Auto-discovers verified models in `--model-dir ~/.cache/holovoice-models/` (`ten-vad.onnx` / `silero_vad_v5.onnx` VAD utterance buffering + `SenseVoiceSmall` / `X-ASR 480ms` / `Paraformer` + **`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` 192-dim CAM++**).
  2. **`mlx-whisper`**: Native Apple Silicon MLX Whisper (`--mlx-model mlx-community/whisper-large-v3-turbo`).
  3. **`faster-whisper`**: CTranslate2 Whisper (`--whisper-model small` / `large-v3-turbo`).
  4. **`whispercpp`**: Bridges VAD-buffered utterances over `multipart/form-data` WAV to `whisper-server /inference`.
- **Execution & Endpoints**: Runs VAD utterance buffering + `ThreadPoolExecutor` (`--workers 2`), exposing HTTP (`:9489`: `GET /health`, `POST /v1/transcribe`, `POST /v1/embed`, `POST /v1/enroll`), WebSocket (`:9490`: `/ws/asr`), and optional `--unix-socket`.

### 2.2 OpenAI Realtime GA (`--provider openai`, `engine/internal/providers/openai.go`)

| Parameter | Default / Behavior | Env Var |
| --- | --- | --- |
| Base WebSocket URL | `wss://api.openai.com/v1/realtime` | `OPENAI_REALTIME_BASE_URL` / `OPENAI_REALTIME_URL` |
| API Key | Required for cloud endpoint (optional on `127.0.0.1` / `localhost` for self-hosted `speaches`) | `OPENAI_API_KEY` |
| Model | `gpt-4o-transcribe` (`gpt-4o-mini-transcribe`, `gpt-live-transcribe`, `gpt-realtime`) | `OPENAI_TRANSCRIBE_MODEL` / `OPENAI_REALTIME_MODEL` |
| Protocol | `"ga"` (omits `OpenAI-Beta` header) or `"beta"` (`OpenAI-Beta: realtime=v1`) | `OPENAI_REALTIME_PROTOCOL` |
| VAD Mode | `semantic_vad` (`server_vad`, or `client`) | `OPENAI_VAD_MODE` |
| Language Hint | Optional ISO-639-1 (`en`, `zh`, `ja`, ...) | `OPENAI_TRANSCRIBE_LANG` |

- Normalizes GA transcription URLs (`?intent=transcription`), resamples `16 kHz` PCM16 to `24 kHz` mono PCM16 LE (`input_audio_buffer.append`), and supports client-side RMS VAD commit (`-34.0 dBFS`, `450 ms` silence) for `gpt-live-transcribe`.

### 2.3 ByteDance Volcengine Doubao SAUC v3 (`--provider doubao`, `engine/internal/providers/doubao.go`)

| Parameter | Default / Behavior | Env Var |
| --- | --- | --- |
| SAUC v3 URL | `wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async` | `DOUBAO_SAUC_URL` |
| Opt-in Dialogue URL | `wss://openspeech.bytedance.com/api/v3/realtime/dialogue` | `DOUBAO_DIALOGUE_URL` |
| Unified Auth Key | `X-Api-Key` header | `DOUBAO_API_KEY` |
| App / Access Pair | `X-Api-App-Key` + `X-Api-Access-Key` headers | `DOUBAO_APP_KEY`, `DOUBAO_ACCESS_KEY` |
| Resource ID | `volc.seedasr.sauc.duration` (or `volc.speech.dialog` opt-in) | `DOUBAO_RESOURCE_ID` |
| Connection Trace | Unique per-session UUID in `X-Api-Connect-Id` / `X-Api-Request-Id` | Auto-generated |

#### Volcengine 4-Byte Big-Endian Binary Header Codec

```text
Byte 0: [ ProtocolVersion (4b: 0x1) | HeaderSizeWords (4b: 0x1 -> 4 bytes) ]
Byte 1: [ MessageType     (4b)      | MessageFlags    (4b)                ]
Byte 2: [ Serialization   (4b)      | Compression     (4b: 0x0 none / 0x1 gzip) ]
Byte 3: [ Reserved        (8b: 0x00)                                      ]
```

- Message types: `0x1` (`FullClientRequest`), `0x2` (`AudioOnlyRequest`), `0x9` (`FullServerResponse`), `0xF` (`ServerErrorResponse`).
- Streams `16 kHz` (or `24 kHz`) PCM16 LE mono frames with `enable_nonstream: true` and `show_utterances: true`, mapping `definite: false|true` to `caption.partial` and `caption.final`.

### 2.4 Deepgram Nova-3 Streaming (`--provider deepgram`, `engine/internal/providers/deepgram.go`)

| Parameter | Default / Behavior | Env Var |
| --- | --- | --- |
| WebSocket URL | `wss://api.deepgram.com/v1/listen` | `DEEPGRAM_WS_URL` |
| Auth Header | `Authorization: Token <key>` | `DEEPGRAM_API_KEY` |
| Model | `nova-3` | `DEEPGRAM_MODEL` |
| Language | `multi` (Nova-3 multilingual code-switching) or ISO code | `DEEPGRAM_LANGUAGE` |

- Streams `encoding=linear16&sample_rate=16000&channels=1&interim_results=true&punctuate=true&smart_format=true&diarize=true&utterance_end_ms=1000&vad_events=true` with automatic WebSocket reconnect, stereo `ChannelHint` preservation, and `TimestampedAudioBuffer` alignment for 192-dim CAM++ voiceprint extraction.

---

## 3. Decoupled Real-Time Bilingual Translator (100% GMS-Free)

Wired uniformly across **all** ASR tiers (Android `ClausePrefixTranslator.kt` + Go `engine/internal/translate/translator.go`) without ever depending on Google ML Kit Translate:

| Backend (`--translator` / `HOLOVOICE_TRANSLATOR`) | Default Endpoint | Default Model | Env Vars / Auth |
| --- | --- | --- | --- |
| `local` / `mlx` / `openai-compat` | `http://127.0.0.1:8080/v1/chat/completions` | `HY-MT1.5-1.8B` | `HOLOVOICE_TRANSLATE_URL` / `LOCAL_TRANSLATE_URL`, `HOLOVOICE_TRANSLATE_MODEL` |
| `ollama` | `http://127.0.0.1:11434` | `qwen2.5:3b` | `OLLAMA_URL`, `OLLAMA_TRANSLATE_MODEL` / `OLLAMA_MODEL` |
| `openai` | `https://api.openai.com/v1/chat/completions` | `gpt-4o-mini` | `OPENAI_API_KEY` or `HOLOVOICE_TRANSLATE_API_KEY` |
| `doubao` | `https://ark.cn-beijing.volces.com/api/v3/chat/completions` | `doubao-1-5-lite-32k-250115` | `DOUBAO_ARK_API_KEY` / `HOLOVOICE_TRANSLATE_API_KEY` |
| `deepl` | `https://api-free.deepl.com/v2/translate` (`:fx`) / `https://api.deepl.com/v2/translate` | `deepl` | `DEEPL_API_KEY` / `HOLOVOICE_TRANSLATE_API_KEY` |
| `auto` / `none` | Auto-probes local endpoint first -> configured cloud key -> truthful offline status | — | Never fabricates fake translations in airplane mode |

- **Clause-Level Prefix-Commit (`ClausePrefixTranslator.kt`)**: Splits streaming utterances at punctuation boundaries (`。！？，；：.!?,;:`), translates and locks each closed clause once, and throttles unstable tail translation (`>= 12 chars` @ `650 ms` or `>= 6 chars` @ `1200 ms`) with an LRU cache (`256` entries) so bilingual MR cards never flicker.

---

## 4. PICO OS 6 Cloud Crystal Multi-Window UX & Ergonomics

HoloVoice XR enforces visionOS -> PICO OS 6 Cloud Crystal ergonomics (`CE-001`–`CE-016` verified by `pico-space-pro-kit/tools/spatial-lint`):

- **Multi-Container Spatial Graph (`HoloVoiceSpatialApp.kt`)**:
  1. `DefaultWindowContainer` (`holovoice_main_window`, `1240×760 dp` planar): Leading vertical rail (`<= 3` views: Spatial MR / Bilingual Dialogue / Feishu Transcript) + single bottom pill ornament + zero dual headers.
  2. `WindowContainer` (`holovoice_transcript_window`, `960×700 dp` planar): Detachable `HoloVoiceTranscriptWindow` with searchable speaker timeline (explicit tap, zero `autoFocus`), voiceprint roster, and `SRT` / `WebVTT` / `Markdown` export.
  3. `Stage` (`holovoice_mr_stage`, passthrough `Immersion(0, 0, 25)`): Full Space MR Stage for cranium-anchored speaker cards and SensePack `WorldAnchor` pinning.
- **Native Inputs & Packaging**:
  - `ControllerTrackingProvider` (Trigger ray-pin, Y/B Back dismiss via `android:enableOnBackInvokedCallback="true"`), confirmation-only HyperSense haptics (zero hover buzz), Simplified Chinese default (`values-zh-rCN/strings.xml` + `web/src/i18n.ts`) with English toggle.
  - WebSpatial `app.webmanifest`: `baseplate_visibility: "hidden"`, `world_alignment: "gravityAligned"`, `world_scaling: "dynamic"`.
  - Android packaging: `arm64-v8a` ABI only, `jniLibs.useLegacyPackaging = false`, verified `16 KB (0x4000)` ELF page alignment (`zipalign -c -P 16 4`), and `PXRC-Package-R1001` 3-layer `1024×1024` spatial icon (`alpha == 255` inscribed circle).
