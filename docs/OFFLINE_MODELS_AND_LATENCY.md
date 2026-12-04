# HoloVoice XR — Offline On-Device Models, Budgets, Audio & Spatial Anti-Bounce Specification

**端侧离线模型清单、内存与热预算、四级延迟表、`AudioSource.UNPROCESSED` 拾音修复与颅骨锚定防抖数学规范**

> **Verified Hardware Baseline / 实机验证基线**: Retail **PICO Space Pro** (`B3110` / Qualcomm Snapdragon 8 Elite `SM8850P` 3 nm 8-core Oryon + Adreno 840 + Hexagon HTP + PICO Luna / `16 GB` LPDDR5X (`15.0 GB` `MemTotal`, `~4.25 GB` live Shared Space `MemAvailable`) / `183 GB` free UFS / Android 16 SDK 36 / Linux `6.12.58` / PICO OS `6.3.x` / China-retail **GMS-free**).

---

## 1. Runtime & Android 16 `SIGILL` Fix (`sherpa-onnx v2.0.3` Static AAR)

Earlier `sherpa-onnx` Android releases (`<= 1.12.x`, shipping older ONNX Runtime binaries) crash with **`SIGILL`** on Qualcomm Snapdragon 8 Elite (`SM8850P`) running Android 16 due to ARMv9 CPU feature-probe instruction traps (`k2-fsa/sherpa-onnx#3490`).

HoloVoice XR locks the Android native runtime to **`sherpa-onnx-static-link-onnxruntime-2.0.3.aar`**:

| Property | Verified Value | Enforcement Location |
| --- | --- | --- |
| **Artifact** | `sherpa-onnx-static-link-onnxruntime-2.0.3.aar` | [`scripts/push-offline-models.sh`](../scripts/push-offline-models.sh) |
| **Verified Download URL** | `https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-static-link-onnxruntime-2.0.3.aar` | [`scripts/push-offline-models.sh`](../scripts/push-offline-models.sh) |
| **Verified Size** | `39,999,115` bytes (`38.15 MiB` / `40.00 MB`) | Gitignored via [`android/app/libs/.gitignore`](../android/app/libs/.gitignore) |
| **ONNX Runtime** | Statically linked ORT `>= 1.24.4` (fixes Android 16 `SM8850P` `SIGILL #3490`) | Bundled inside AAR |
| **ABI Filter** | `arm64-v8a` only (strips `x86`/`armeabi-v7a` bloat) | [`android/app/build.gradle.kts`](../android/app/build.gradle.kts) |
| **16 KB ELF Page Alignment** | `PT_LOAD` `0x4000`, `jniLibs.useLegacyPackaging = false`, `noCompress += ".onnx"` | Verified in CI via `zipalign -c -P 16 4` |

> **Repository Hygiene Rule**: Large binary artifacts (`*.aar`, `*.onnx`, `*.gguf`) are **never committed to git**. Run `./scripts/push-offline-models.sh --with-aar --download-only` before building locally; GitHub Actions fetches and caches the AAR automatically.

---

## 2. Verified GMS-Free Offline Model Matrix / 实测离线模型与精确校验尺寸

All 5 models below are downloaded by [`scripts/push-offline-models.sh`](../scripts/push-offline-models.sh) into `~/.cache/holovoice-models/` and pushed via ADB to `/sdcard/Android/data/dev.holovoice.xr/files/models/` (with an on-device UFS mirror to `/sdcard/Android/data/dev.holovoice.xr.debug/files/models/` when the debug build is installed). Discovery order is implemented in [`OfflineModelRegistry.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/OfflineModelRegistry.kt).

| Component / 模块 | Model Artifact / 模型文件 | Exact Verified URL | Archive / Download Size | Extracted On-Device Size | Runtime Config (`OnDeviceSpeechEngine.kt`) |
| --- | --- | --- | --- | --- | --- |
| **Primary VAD** | `ten-vad.onnx` | `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/ten-vad.onnx` | `332,211 B` (`0.32 MiB`) | `0.32 MiB` | `windowSize = 256` (`16 ms` hop @ 16 kHz), `threshold = 0.50`, `minSilenceDuration = 0.38 s`, `minSpeechDuration = 0.25 s`, `maxSpeechDuration = 12.0 s`, `numThreads = 1` |
| **Fallback VAD** | `silero_vad_v5.onnx` | `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx` | `2,313,101 B` (`2.21 MiB`) | `2.21 MiB` | `windowSize = 512` (`32 ms` hop @ 16 kHz), same endpoint thresholds, `numThreads = 1` |
| **1st-Pass Streaming ZH-EN + Punct ASR** | `sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05` | `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2` | `133,895,136 B` (`127.69 MiB`) | **`161.51 MiB`** (`encoder.int8.onnx` `148.09 MiB` + `decoder.onnx` `10.79 MiB` + `joiner.int8.onnx` `2.46 MiB` + `tokens.txt` `0.06 MiB` + `bpe.model` `0.11 MiB`) | `greedy_search`, `featureDim = 80`, `numThreads = 2`, `enableEndpoint = true` (`rule1: 2.4s`, `rule2: 0.9s`, `rule3: 15s`) |
| **2nd-Pass Multilingual + LangID + Emotion** | `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09` | `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2` | `165,783,878 B` (`158.10 MiB`) | **`226.43 MiB`** (`model.int8.onnx` `226.13 MiB` + `tokens.txt` `0.30 MiB`) | `language = "auto"`, `useInverseTextNormalization = true`, `greedy_search`, `numThreads = 2`, outputs `zh/en/ja/ko/yue` LangID + emotion tags |
| **192-dim Speaker Diarization** | `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` | `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` *(exact upstream tag spelling: `recongition`)* | `28,281,165 B` (`26.97 MiB`) | `26.97 MiB` | `192-dim` L2-normalized bilingual ZH/EN embedding, `numThreads = 2`, gated at `>= 0.8 s` extraction / `>= 1.0 s` cluster mutation |
| **Total Core Speech Pack** | **5 Models (Zero Cloud / Zero GMS)** | — | **`315.29 MiB`** (`330.6 MB` download) | **`417.44 MiB`** (`437.7 MB` on UFS) | Single serialized JNI worker thread (`holovoice-sherpa-ondevice`) guarantees zero native races |
| **Optional Air-Gapped Translator** | `tencent/HY-MT1.5-1.8B` (`Q4_K_M` GGUF) | Local `llama-server` on `127.0.0.1:8080` (or Mac Ollama `:11434` / MLX) | `~1.1 GB` | `~1.1 GB` on UFS | Probed via `GET http://127.0.0.1:8080/v1/models`; replaces Google ML Kit Translate (blocked on GMS-free China retail Space Pro) |

### 2.1 On-Device Directory Discovery Order (`OfflineModelRegistry.candidateModelDirs`)

1. `context.getExternalFilesDir(null)/models` (canonical: `/sdcard/Android/data/dev.holovoice.xr/files/models`)
2. `context.filesDir/models`
3. `/sdcard/Android/data/dev.holovoice.xr/files/models`
4. `/sdcard/Android/data/dev.holovoice.xr.debug/files/models`
5. `/data/local/tmp/holovoice-models`

Core offline readiness requires at least `VAD (TEN-VAD or Silero v5)` + `(X-ASR 480ms OR SenseVoiceSmall)`. When `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` is also present, 192-dim bilingual voiceprint enrollment and multi-speaker diarization unlock automatically.

---

## 3. Snapdragon 8 Elite (`SM8850P`) RAM & Thermal Budgets / 内存与热设计预算

### 3.1 Memory Discipline (`~4.25 GB` Shared Space `MemAvailable` Ceiling)

On retail Space Pro (`15.0 GB` Linux `MemTotal`), the PICO OS 6 spatial compositor, VST passthrough pipeline, tracking daemons, and Shared Space windows leave **`~4.25 GB` live `MemAvailable`**. Exceeding `~3.5 GB` RSS in Shared Space risks triggering Android 16 `lmkd` kills of background services or 90 Hz reprojection drops.

| Configuration / 运行组合 | Disk Footprint (UFS) | Estimated Active RSS (ARM64) | Share of `4.25 GB` Shared Space Headroom | Operational Verdict / 结论 |
| --- | --- | --- | --- | --- |
| **Speech Core Only** (`TEN-VAD` + `X-ASR 480ms` + `SenseVoiceSmall` + `CAM++ 192d`) | `417 MiB` | **`~520 – 680 MB`** | `~12% – 16%` | **Always-on safe** in both Shared Space and Full Space MR Stage alongside other spatial apps |
| **Speech Core + Local `HY-MT1.5-1.8B` (`Q4_K_M`, `-c 2048`)** | `~1.55 GB` | **`~2.0 – 2.5 GB`** | `~47% – 59%` | **Safe air-gapped co-residency** in Shared Space (`< 3.5 GB` redline) for full airplane-mode bilingual captions |
| **Tier 2 Mac LAN Offload (`holovoice-daemon :9488`)** | `0 MB` models on headset | **`~95 – 140 MB`** (UI + AudioRecord + WS) | `~2% – 3%` | **Ultra-lightweight**: offloads `whisper-large-v3-turbo` / `Qwen2.5-7B+` to Mac while keeping Space Pro cool |

### 3.2 CPU Thread Pinning & Thermal Envelope

- **Serialized JNI Pipeline**: `OnDeviceSpeechEngine` dispatches VAD, streaming decode, 2nd-pass refinement, and CAM++ extraction onto a single daemon worker (`holovoice-sherpa-ondevice`) so `X-ASR` (`numThreads = 2`), `SenseVoiceSmall` (`numThreads = 2`), and `CAM++` (`numThreads = 2`) **never run simultaneously across 6+ cores**.
- **Peak vs. Sustained Load**:
  - **Silence / ambient idle**: Only `TEN-VAD` (`0.32 MiB`, `1` thread, `16 ms` hop) executes — negligible `< 2%` single-core load.
  - **Active speech**: `X-ASR 480ms` int8 Zipformer runs incremental transducer frames on `2` CPU threads (`~12–18%` Oryon load); `SenseVoiceSmall` + `CAM++` burst once per utterance endpoint (`200–450 ms` compute burst, then idle).
  - **Compute Puck Airflow**: Because Space Pro houses the `SM8850P` inside the tethered pocket compute puck, avoid burying the puck inside an insulated pouch during multi-hour `Speech + HY-MT1.5-1.8B` airplane sessions, or flip to **Tier 2 Mac LAN (`Mac算力`)** at a desk for zero headset thermal load.

---

## 4. End-to-End Latency Table Across All 4 Compute Tiers / 四级算力端到端延迟表

| Pipeline Stage / 阶段 | Tier 1: On-Device Offline (`离线端侧`) | Tier 2: Mac LAN (`Mac算力`, `:9488`) | Tier 3: Phone QR Companion (`手机伴侣`) | Tier 4: Cloud Realtime (`云端实时`) | Mechanism / Engineering Notes |
| --- | --- | --- | --- | --- | --- |
| **Audio Capture Chunk** | `64 ms` (`1024` samples @ 16 kHz) | `64 ms` (+ `< 5 ms` LAN / `~7 ms` wireless bridge) | `64 – 100 ms` (`AudioWorklet` / `ScriptProcessor` -> LAN WS) | `64 – 100 ms` (+ WAN RTT) | `PcmAudioStreamer` (`DEFAULT_CHUNK_DURATION_MS = 64`) |
| **VAD Speech Gate** | **`16 ms`** (`TEN-VAD`, 256-sample hop) / `32 ms` (`Silero v5`) | `16 – 32 ms` (`TEN-VAD` / `Silero v5` in `worker.py`) | `16 – 32 ms` (on receiving Space Pro / daemon) | Provider VAD (`semantic_vad` / Deepgram `vad_events` / Doubao) | Eliminates ambient wind/keyboard hallucinations |
| **1st-Pass Partial Subtitle** | **`~180 – 480 ms`** (`X-ASR 480ms` streaming Zipformer) | **`~250 – 550 ms`** (`sherpa-onnx` / `mlx-whisper` throttled partials) | Adds `~15 – 40 ms` LAN WS hop over active ASR tier | **`~250 – 600 ms`** (OpenAI GA / Doubao SAUC v3 / Deepgram Nova-3) | Streaming draft displayed immediately in Cloud Crystal card |
| **Endpoint & 2nd-Pass Final + 192-dim CAM++** | `380 ms` silence window + `~160 – 320 ms` (`SenseVoiceSmall` + `CAM++`) | `380 ms` silence + `~120 – 280 ms` (Mac M-series CPU/MLX) | Same as active ASR backend (`source_role=interlocutor_mic`) | `300 – 800 ms` after endpoint (`definite: true` / `utterance_end_ms`) | Locks final punctuation, LangID, emotion, and speaker centroid |
| **Bilingual Clause-Prefix Translation** | **`~120 – 320 ms`** (local `HY-MT1.5-1.8B` `:8080`) | **`~100 – 250 ms`** (Mac MLX / Ollama `:11434`) | Shared active translator | **`~220 – 550 ms`** (OpenAI `gpt-4o-mini` / Doubao Ark / DeepL) | `ClausePrefixTranslator`: locks completed clauses on `。！？，；：.!?,;:`; throttles live tail `>= 12 chars` @ `650 ms` |
| **Spatial Anchor Projection** | **`< 2 ms`** (`StagePoseHistory.atCapture` + 3D One-Euro) | `< 2 ms` (client-side 90 Hz) | `< 2 ms` (client-side 90 Hz) | `< 2 ms` (client-side 90 Hz) | Runs at native display cadence decoupled from ASR latency |

---

## 5. The `AudioSource.UNPROCESSED` Fix & Zero-Word-Loss Failover / 原始拾音修复与断网无损容灾

### 5.1 Why Standard Headset Mic Capture Fails for Face-to-Face Captions

XR headsets apply aggressive near-field beamforming, acoustic echo cancellation (AEC), and noise suppression when apps open `MediaRecorder.AudioSource.VOICE_COMMUNICATION` or `VOICE_RECOGNITION`. That DSP chain is tuned for voice calls — it **actively suppresses the person standing 1.5–3 meters in front of you**, starving ASR of interlocutor speech!

### 5.2 Exact Implementation (`PcmAudioStreamer.kt` + `HoloVoiceAudioService.kt`)

1. **Default Unprocessed Capture with Hardware Fallback Cascade**:
   ```text
   AudioSourceMode.UNPROCESSED (default) -> MediaRecorder.AudioSource.UNPROCESSED
                                         -> fallback: MediaRecorder.AudioSource.CAMCORDER
                                         -> fallback: MediaRecorder.AudioSource.MIC
   ```
   - Users can also explicitly switch between **原始拾音 (`UNPROCESSED`, recommended)**, **环境麦克风 (`CAMCORDER`)**, and **标准麦克风 (`MIC`)** live in Engine Settings (`HoloVoiceModels.kt:AudioSourceMode`).
   - Capture format: **`16,000 Hz` signed 16-bit little-endian PCM**, `64 ms` chunks (`1,024` frames/chunk), mono or dual-TX USB stereo (`?channels=2` L/R split via `classifyStereoSplit`, `ratio >= 0.56` routes Left -> `me`, Right -> interlocutor).
   - **Zero Synthetic Audio**: Contains zero sine-wave or fake loopback fallbacks; missing permission emits `CaptureError.PERMISSION_REQUIRED` and triggers the runtime onboarding card.
2. **Android 16 Foreground Microphone Service (`HoloVoiceAudioService`)**:
   - Declared with `android:foregroundServiceType="microphone"` (`ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE`, notification ID `9488`, low-importance silent channel `holovoice_mic_capture`), keeping `AudioRecord` uninterrupted across Shared Space, Full Space MR Stage, and detached multi-window focus switches.
3. **1.0-Second Replay Ring Buffer (`PcmReplayRingBuffer`)**:
   - Retains the latest **`32,000` bytes** (`1.0 s` @ 16 kHz mono PCM16, or `64,000` bytes stereo) in a thread-safe fixed-capacity ring.
   - When switching or failing over from Tier 2 Mac LAN / Tier 4 Cloud back to Tier 1 On-Device Offline mid-utterance, the ring replays the last second directly into `OnDeviceSpeechEngine` so opening syllables are never dropped.

---

## 6. Online 192-dim CAM++ Speaker Diarization & Wearer Voiceprint Math

Implemented identically across Android ([`SpeakerClusteringEngine.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/diarize/SpeakerClusteringEngine.kt)) and Go ([`engine/internal/diarize/registry.go`](../engine/internal/diarize/registry.go)):

1. **Real VAD-Gated Wearer Enrollment (`>= 2,500 ms`)**:
   - Collects **only** frames where `vadActive == true && rms >= 0.015f` until `voicedDurationMs >= 2500 ms`.
   - Computes 3 overlapping **192-dim CAM++** embeddings (full utterance + first half + second half), L2-normalizes each vector, averages them, and L2-normalizes the resulting unit centroid $\hat{c}_{\text{me}} \in \mathbb{S}^{191}$.
   - Persists offline in app-private `filesDir/holovoice_voiceprints.json` (`VoiceprintStore.kt`) and syncs to `holovoice-daemon` SQLite (`~/.local/share/holovoice/holovoice.db`) via `POST /api/v1/speakers/enroll` (`embedding: float[192]` or real `pcm_b64`).
2. **Cosine Matching + Near-Field Wearer Bias**:
   $$s_i = \frac{\langle \hat{e}, \hat{c}_i \rangle}{\|\hat{e}\|_2 \|\hat{c}_i\|_2} + \begin{cases} b_{\text{self}} & \text{if } i = \text{me},\ \text{enrolled},\ \text{near-field active} \\ 0 & \text{otherwise} \end{cases}$$
   - Match threshold: `0.52` (`DEFAULT_MATCH_THRESHOLD`).
   - Near-field wearer bias: `+0.08` on-device when `nearFieldRms >= 0.14f` (`+0.14` on Go daemon when energy `>= -20.0 dBFS`).
3. **Anti-Thrashing & Anti-Flicker Guards**:
   - **Minimum Clean-Speech Gate (`>= 1,000 ms`)**: Short interjections (`"嗯"`, `"yeah"`, `< 1.0 s`) **never** mutate existing centroids and **never** spawn spurious `Speaker N` entries.
   - **Interlocutor EMA Centroid Refinement (`alpha = 0.15`)**: On clean `>= 1.0 s` matched interlocutor utterances, updates $\hat{c}_i \leftarrow \mathrm{norm}((1 - \alpha)\hat{c}_i + \alpha \hat{e})$ while keeping enrolled wearer `"me"` anchored unless explicitly re-enrolled.
   - **400 ms Flicker Hysteresis**: Prevents rapid speaker label flip-flopping inside a `400 ms` switching window (`DEFAULT_FLICKER_HYSTERESIS_MS = 400L`).

---

## 7. Cranium-Anchored Anti-Bounce Spatial Math / 颅骨锚定防抖与唇动关联数学模型

Implemented in [`SpatialAnchorEngine.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/spatial/SpatialAnchorEngine.kt), [`CameraFaceTrackSession.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/spatial/CameraFaceTrackSession.kt), and [`PicoSpatialTrackingBridge.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/spatial/PicoSpatialTrackingBridge.kt).

### 7.1 Why Never Anchor to Chin Landmark 152

When a person talks, their mandible (chin landmark 152) oscillates `2–4 cm` vertically at `3–6 Hz`. Anchoring a subtitle card relative to the chin makes the card bounce up and down with every syllable, causing severe MR eye strain.

HoloVoice anchors **strictly to rigid cranium geometry** and offsets downward to upper-chest height:

$$p_{\text{cranium}} = \begin{cases} \left(\frac{x_L + x_R}{2},\ \frac{y_L + y_R}{2}\right) & \text{when } \text{leftEye}, \text{rightEye} \text{ detected} \\ \left(x_{\text{center}},\ y_{\text{top}} + 0.35 \cdot h_{\text{box}}\right) & \text{bounding-rect fallback (upper 35\%)} \end{cases}$$

Distance estimation from inter-ocular / cranium normalized width $w_{\text{cranium}}$ (clamped to `[0.95 m, 3.6 m]`):

$$d = \mathrm{clamp}\!\left(\frac{0.215}{\max(w_{\text{cranium}}, 0.05)},\ 0.95,\ 3.60\right)$$

Yaw-only billboard Cartesian position with rigid upper-chest vertical drop (`CRANIUM_UPPER_CHEST_OFFSET_Y_M = -0.32 m`):

$$\begin{aligned}
x &= d \cos(\theta_{\text{el}}) \sin(\theta_{\text{az}}) \\
y &= d \sin(\theta_{\text{el}}) - 0.32 \\
z &= -d \cos(\theta_{\text{el}}) \cos(\theta_{\text{az}})
\end{aligned}$$

### 7.2 Exposure-Time 6DoF Pose Registration (`StagePoseHistory.atCapture`)

Camera frames arrive `20–50 ms` after optical exposure. Registering a face observation against the *current* HMD pose smears subtitles laterally whenever you turn your head.

- `PicoSpatialTrackingBridge` streams live `HMDTrackingProvider` 6DoF poses into `StagePoseHistory` (`capacity = 180` samples, monotonic `elapsedRealtimeNanos`).
- `CameraFaceTrackSession` tags every face frame with `CaptureResult.SENSOR_TIMESTAMP` ($t_{\text{cap}}$).
- `StagePoseHistory.atCapture(t_cap)` brackets surrounding samples $[t_0, t_1]$ with $u = \mathrm{clamp}((t_{\text{cap}} - t_0) / (t_1 - t_0), 0, 1)$ and interpolates:
  $$\mathbf{p}(t_{\text{cap}}) = \mathbf{p}_0 + u(\mathbf{p}_1 - \mathbf{p}_0), \qquad \mathbf{q}(t_{\text{cap}}) = \mathrm{slerp}(\mathbf{q}_0, \mathbf{q}_1, u)$$
- World speaker azimuth & elevation are then anchored against the exposure-time pose $(\text{yaw}_{\text{cap}}, \text{pitch}_{\text{cap}})$ using camera FOV (`86°` H / `62°` V).

### 7.3 Adaptive 3D One-Euro Filter + Strict `2 cm` Deadzone (`OneEuroFilter3D`)

After converting cranium tracks to world 3D coordinates, `OneEuroFilter3D` eliminates stationary micro-shimmer without adding sluggish lag when a speaker walks across the room:

1. **Strict Euclidean Deadzone (`DEFAULT_DEADZONE_M = 0.02 m`)**:
   If $\|\mathbf{p}_{\text{raw}} - \mathbf{p}_{\text{locked}}\|_2 < 0.02\text{ m}$, hold $\mathbf{p}_{\text{locked}}$ verbatim (zero micro-jitter).
2. **Per-Axis One-Euro Adaptive Low-Pass Filter** (Casiez et al., CHI 2012; defaults: $f_{c,\min} = 1.1\text{ Hz}$, $\beta = 0.35$, $f_{c,d} = 1.0\text{ Hz}$):
   $$\alpha(f_c, \Delta t) = \frac{1}{1 + \frac{1}{2\pi f_c \Delta t}}, \qquad \hat{\dot{x}}_t = \alpha(f_{c,d}, \Delta t)\frac{x_t - \hat{x}_{t-1}}{\Delta t} + (1 - \alpha(f_{c,d}, \Delta t))\hat{\dot{x}}_{t-1}$$
   $$f_c = f_{c,\min} + \beta |\hat{\dot{x}}_t|, \qquad \hat{x}_t = \alpha(f_c, \Delta t) x_t + (1 - \alpha(f_c, \Delta t)) \hat{x}_{t-1}$$

### 7.4 Lip-Motion `jawOpen` ↔ VAD Speaker Lock (`LipMotionVadCorrelator`)

To bind anonymous audio clusters (`Speaker 1`, `Speaker 2`) to the exact physical face speaking in a multi-person room:

1. **Lip-Motion Energy (`CameraFaceTrackSession`)**: Tracks temporal mouth-to-eye vertical ratio $r_t = (y_{\text{mouth}} - y_{\text{eyeMid}}) / h_{\text{box}}$ against a slow EMA baseline $\bar{r}_t = 0.92\,\bar{r}_{t-1} + 0.08\,r_t$, producing normalized energy $J_t = \mathrm{clamp}(9.5 \cdot |r_t - \bar{r}_t|,\ 0,\ 1)$.
2. **Temporal Cross-Correlation (`LipMotionVadCorrelator`)**: Over a sliding **`1,800 ms`** window, pairs each speaker's `VadTelemetry` energy sample $V_k$ with the nearest face-track `jawOpen` sample $J_k$ within `|dt| <= 160 ms` (`maxExposureSkewMs`) and computes normalized cosine correlation:
   $$\rho(\text{speaker}, \text{face}) = \frac{\sum_k V_k J_k}{\sqrt{\sum_k V_k^2}\sqrt{\sum_k J_k^2}}$$
   When $\rho \ge 0.55$ (`lockThreshold`, minimum 3 matched samples), `SpeakerID <-> FaceTrackID` locks automatically so the speaker's card tracks their cranium.

### 7.5 Always-Ready 4-Mode Anchoring Fallback Hierarchy

| Priority | Mode (`AnchoringMode`) | Trigger / Hardware | Behavior |
| --- | --- | --- | --- |
| 1 | **`AUTO_FACE_STAGE`** | Full Space MR Stage + `CAMERA` granted | Cranium `y - 0.32 m` + `StagePoseHistory.atCapture` + 3D One-Euro (`2 cm` deadzone) + `jawOpen` ↔ VAD lock |
| 2 | **`GAZE_PIN`** | 1-Pinch **"钉在此处 / Pin Here"** or 6DoF Controller Trigger | Pins PICO SensePack `WorldAnchor` along priority ray: **Eye Gaze -> 6DoF Controller Aim -> HMD Forward** at `1.65 m` (`[1.0 m, 3.5 m]`) |
| 3 | **`RADIAL_SEAT_MAP`** | Shared Space / Camera-Off meetings | Instant circular table presets at **9 (`-56°`, `1.75 m`)**, **10 (`-26°`, `1.65 m`)**, **12 (`0°`, `1.65 m`)**, **2 (`+26°`, `1.65 m`)**, **3 (`+56°`, `1.75 m`)** o'clock |
| 4 | **`PERIPHERAL_HUD`** | Speaker outside `±32°` horizontal half-FOV | Shows directional edge chevron (`OFF_FOV_LEFT` / `OFF_FOV_RIGHT`) with live speaker angle for 1-tap turn focus, while wearer `"Me"` stays calmly docked at the bottom edge (`y = -0.38 m, z = -1.25 m`) |

---

## 8. Provisioning & Verification Checklist

```bash
# 1. Fetch verified AAR + 5 GMS-free offline ONNX models (~353 MiB total download)
./scripts/push-offline-models.sh --with-aar --serial <adb-serial>

# 2. Verify pushed models on PICO Space Pro
adb -s <adb-serial> shell "ls -lh /sdcard/Android/data/dev.holovoice.xr/files/models/"

# 3. Verify 16 KB ELF alignment & run on-device/translation/spatial unit tests
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
zipalign -c -P 16 4 app/build/outputs/apk/debug/app-debug.apk
```

---

## 9. In-App Model Supply (T23): Download, Resume, Checksum, Extract, Setup Screen

The ADB script above remains the advanced path. T23 adds a fully in-app, GMS-free supply
chain inside the `models` package so ordinary store users can install the offline pack without
a computer:

| Component | File | Responsibility |
| --- | --- | --- |
| Manifest | [`android/app/src/main/kotlin/dev/holovoice/xr/models/ModelCatalog.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelCatalog.kt) | Five artifacts with verified URLs, exact sizes and SHA-256; configurable mirror base / per-artifact URL overrides (`ModelSourceConfig`) |
| HTTP | [`.../models/ModelHttpTransport.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelHttpTransport.kt) | `ModelHttpTransport` interface + OkHttp production implementation; Range resume |
| Checksums | [`.../models/ModelChecksums.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelChecksums.kt) | Streaming SHA-256 and size verification |
| BZip2 | [`.../models/BZip2InputStream.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/BZip2InputStream.kt) | Dependency-free pure-Kotlin bzip2 decoder (canonical Huffman + inverse MTF + inverse BWT + RLE2); validated byte-identical against system `bzip2 -dc` on the real X-ASR archive (170,291,200 bytes, 0 differing bytes) |
| Tar | [`.../models/TarArchiveExtractor.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/TarArchiveExtractor.kt) | Streaming USTAR/GNU-longname/PAX-skip extraction with path-traversal rejection |
| State machine | [`.../models/ModelSetupRunner.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelSetupRunner.kt) | Installed-check → Range-resume download to `.downloads/*.part` → SHA-256 → atomic rename → loose move or `tar.bz2` extract + top-dir move into the models root → required-entry validation; cancellation and stable error ids (`network`/`checksum`/`extract`/`install_incomplete`) |
| Controller | [`.../models/ModelSetupController.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelSetupController.kt) | `StateFlow<ModelSetupUiState>`, license acceptance persisted in `SharedPreferences`, per-artifact retry / retry-all / cancel / refresh |
| UI | [`.../models/ModelSetupScreen.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelSetupScreen.kt) | Public self-contained `ModelSetupScreen(modifier, controller, onClose)` Composable (simplest call `ModelSetupScreen(onClose = ...)`) plus state-driven `ModelSetupScreenContent`; bilingual copy in [`ModelSetupStrings.kt`](../android/app/src/main/kotlin/dev/holovoice/xr/models/ModelSetupStrings.kt) (zh/en via the same locale switch as `RuntimeStrings`) |

Install destination is the canonical registry directory `context.getExternalFilesDir(null)/models`
(the first candidate in `OfflineModelRegistry.candidateModelDirs`), i.e.
`/sdcard/Android/data/dev.holovoice.xr/files/models`; after install
`OfflineModelRegistry.inspectDir(modelsRoot).status.ready` is true and the existing engine
initialization picks the pack up unchanged.

### 9.1 Verified Manifest Digests (2026-12-04)

The same values are embedded in `ModelCatalog.kt` and emitted by
`./scripts/push-offline-models.sh --print-manifest` (JSON lines); the script also verifies
size + SHA-256 after download unless `--no-verify` is passed.

| Artifact | Bytes | SHA-256 (downloaded artifact) |
| --- | ---: | --- |
| `ten-vad.onnx` | 332,211 | `718cb7eef47e3cf5ddbe7e967a7503f46b8b469c0706872f494dfa921b486206` |
| `silero_vad_v5.onnx` | 2,313,101 | `6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396` |
| `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` | 28,281,165 | `53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b` |
| `sherpa-onnx-x-asr-...-2026-06-05.tar.bz2` | 133,895,136 | `fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74` |
| `sherpa-onnx-sense-voice-...-2025-09-09.tar.bz2` | 165,783,878 | `7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63` |

Extracted model-file digests (for future per-file verification) are recorded in the T23
implementation notes and were used to validate the pure-Kotlin extractor against the real
archives. Model hosting for the store build (mirror URL / checksum policy) remains a
user-confirmed item (backlog section 五.7); `ModelSourceConfig` makes the source switchable
without code changes to the state machine.

### 9.2 Tests and Verification Boundary

- JVM unit tests (`android/app/src/test/kotlin/dev/holovoice/xr/models/`): catalog/manifest
  consistency with `OfflineModelRegistry` paths and digests; SHA-256 vectors; pure-Kotlin
  bzip2 decode of an embedded fixture; tar extraction byte-exactness; path-traversal rejection;
  registry-ready integration from the real layout; runner mock-HTTP coverage of happy path,
  checksum failure, Range resume, server-ignored-Range restart, HTTP/network failure,
  cancellation, archive install and installed-skip.
- The pure-Kotlin bzip2 decoder was additionally validated out-of-band against both real
  production archives via a standalone JVM harness: decompressed output is byte-identical to
  system `bzip2 -dc` for the X-ASR tar (full 170,291,200 bytes; compressed read 133,895,136)
  and the SenseVoice tar (full 243,988,480 bytes; compressed read 165,783,878), 0 differing
  bytes in each comparison.
- **模拟器/真机待验**: a fresh-install emulator/headset run of `ModelSetupScreen`
  (download → verify → extract → ready banner → engine load) and screenshots are the device
  acceptance for T23; end-to-end on-device inference regression stays with T06.
- Partition A (T09 first-run guide, T10 settings) hosts `ModelSetupScreen`; the wiring
  contract is `docs/iterate/contracts/C-T23.md`.

### 9.3 Optional Translation Model: Same Discipline, Separate Runtime Path

T23's "offline translation model follows the same flow" clause is served by the existing
C-owned advanced script [`scripts/spacepro-offline-translator.py`](../scripts/spacepro-offline-translator.py)
(already tracked from the headset-local translation work): it pins SHA-256 for the
`HY-MT1.5-1.8B-Q4_K_M.gguf` weights, the `llama.cpp b12939` android-arm64 runtime archive
and the device `SHA256SUMS` manifest; downloads to a temp file with digest verification and
atomic replace; gates setup on `--accept-model-license` (Tencent license + region
eligibility); and installs/operates `llama-server` at `127.0.0.1:8080` under
`/data/local/tmp/holovoice-offline-mt-b12939` via `setup/start/status/stop`.

This path stays separate from the in-app `ModelSetupScreen` because the translation runtime
is an executable plus native libraries that must be deployed outside the app sandbox (ADB to
`/data/local/tmp`; Android blocks exec from external storage). The five artifacts in
`ModelCatalog` are the in-process sherpa pack loaded from `getExternalFilesDir(null)/models`.
Packaging llama.cpp as APK-native libraries would be an E/build change; the catalog/runner
framework accepts additional `ModelArtifactSpec` entries without state-machine changes.
`py_compile` and `--help` pass for the translator script; its device setup/start is part of
the T06 real-device acceptance.
