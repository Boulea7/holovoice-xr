# HoloVoice XR — PICO Vibe Lab & Space Program 2026 Submission Kit

> **CN Vibe Lab Prefix / 中国区参赛标题前缀**: `【PICO Space Program 参赛作品】HoloVoice XR — 100% 端侧离线空间分人实时字幕与双语翻译`  
> **Global Devpost Track**: Android Track (Kotlin Spatial Compose 6.3.4) · *Best Use of Frontier Models*  
> **Repository**: `https://github.com/Boulea7/holovoice-xr` (MIT License, Open-Source Multi-Tier Speech Stack)

---

## 1. README Showcase Badges (Ready to Embed)

```markdown
[![License: MIT](https://img.shields.io/badge/License-MIT-38bdf8.svg)](LICENSE)
[![PICO OS 6](https://img.shields.io/badge/PICO%20OS%206-Spatial%20Compose%206.3.4-a78bfa.svg)](android/vibelab.yaml)
[![On-Device ARM64 Offline](https://img.shields.io/badge/Offline%20AI-sherpa--onnx%20v2.0.3%20%2B%20CAM%2B%2B-34d399.svg)](scripts/push-offline-models.sh)
[![PXRC-Package-R1001](https://img.shields.io/badge/PXRC--R1001-3--Layer%201024px%20Icon-10b981.svg)](android/app/src/main/res/drawable/)
[![Android 16 16KB ELF](https://img.shields.io/badge/Android%2016-arm64--v8a%20%7C%2016KB%20ELF-f472b6.svg)](android/app/build.gradle.kts)
[![PICO Space Program 2026](https://img.shields.io/badge/PICO%20Space%20Program-2026%20Ready-ec4899.svg)](docs/CONTEST_SUBMISSION_KIT.md)
```

---

## 2. Award Rubric Alignment (CN 100-Pt + Global 4×25%)

| Criterion | HoloVoice XR Implementation |
| :--- | :--- |
| **100% On-Device Offline AI (GMS-Free)** | Bundles Android 16 / Snapdragon 8 Elite safe `sherpa-onnx-static-link-onnxruntime-2.0.3.aar` (fixes SIGILL `#3490`, 16 KB ELF aligned) running `ten-vad` / `silero_vad_v5` + `x-asr-480ms` bilingual streaming ASR + `SenseVoiceSmall` 2nd-pass multilingual refinement + `3dspeaker CAM++` 192-dim speaker diarization + decoupled real-time bilingual translation. |
| **Spatial Speaker Anchoring & Multi-Window** | Anchors calm Cloud Crystal subtitles below each active speaker in Full/Mixed MR Space (SpatialML/face + lip-motion `jawOpen` ↔ VAD correlation + One-Euro smoothing + Gaze-Pin `WorldAnchor` & radial seat fallback), paired with a detachable **`HoloVoiceTranscriptWindow`** for searchable bilingual transcript review & SRT/VTT/Markdown export. |
| **4-Tier Elastic Compute Router** | Seamlessly switches across **Tier 1 On-Device Offline** (zero network), **Tier 2 Mac/PC LAN Offload** (`:9488`, `_holovoice._tcp`), **Tier 3 Zero-Install Phone Companion Mic** (`GET /companion` + QR), and **Tier 4 Cloud Realtime** (OpenAI Realtime GA / Doubao SAUC v3 / Deepgram Nova-3). |
| **Wearer Voiceprint & Zero Toy Fallbacks** | Real `AudioRecord` inside Android 16 `FOREGROUND_SERVICE_MICROPHONE` with `>=2.5s` VAD-gated `"ME"` CAM++ voiceprint enrollment; zero synthetic sine waves, zero scripted demo conversations. |
| **Ergonomics & Compliance** | Simplified Chinese default + English i18n, `>=60dp` hit targets, `rememberSpatialHapticFeedback()` + `OnBackInvokedCallback`, `PXRC-Package-R1001` 3-layer `1024×1024` icon (`layer_0` `circleMinA == 255`), 16 KB ELF alignment. |

---

## 3. `<3 Min` Real On-Headset Demo Shotlist (`02:45` Total)

| Timecode | Segment | Exact On-Headset Action & Narration |
| :---: | :--- | :--- |
| **`0:00 – 0:15`** | **Spatial Wonder Hook** | Live PICO Space Pro VST passthrough with Airplane Mode / offline indicator visible: two real speakers talk in Chinese & English; crisp Cloud Crystal bilingual subtitles float beneath each speaker's head/upper-chest anchor in real time with speaker tags (`ME` vs `Speaker 1`). |
| **`0:15 – 0:40`** | **100% Offline Verification & Enrollment** | Show the `>=2.5s` real microphone `"ME"` CAM++ voiceprint enrollment ring filling from live voice energy, then show `Tier 1 · 端侧纯离线` status confirming zero cloud calls. |
| **`0:40 – 1:45`** | **Multi-Window & Elastic Tier Loop** | Open detached **`HoloVoiceTranscriptWindow`** beside the MR caption stream -> search/rename a speaker -> scan the QR code to pair a zero-install Phone Companion Mic (`/companion`) for noisy rooms -> demonstrate live bilingual translation + SRT/Markdown export. |
| **`1:45 – 2:20`** | **Architecture & Engineering Highlights** | Show the 4-tier speech & translation Mermaid pipeline, highlighting `sherpa-onnx v2.0.3` Snapdragon 8 Elite Android 16 fix, 192-dim unified CAM++ embedding space, and `spatial-lint` / 16 KB ELF verification. |
| **`2:20 – 2:45`** | **1-Command Repro & Closing** | Show `./scripts/push-offline-models.sh` + APK install; close with MIT open-source extensibility and OpenLark meeting subtitle bridge. |

---

## 4. Vibe Lab Media & Verification Asset Checklist

### v0.2.0 legacy media (dark-era captures, archived)

- [x] `PXRC-Package-R1001` 3-layer `1024×1024` icon (`icon_3d_layer_0/1/2.png` + `icon_3d_sdf_0/1/2.png`, `layer_0` `circleMinA == 255`)
- [x] `2560×1440` Wide Showcase Banner — v0.2.0 dark composite now archived at `android/assets/archive/banner-wide-v0.2.0-dark-2560x1440.png` (originally `android/assets/banner-wide-2560x1440.png`), derived from verified privacy-scrubbed real on-headset capture (`spacepro system preflight` 5/5 OK)
- [x] `1024×1024` Square Showcase Banner — v0.2.0 dark composite now archived at `android/assets/archive/banner-square-v0.2.0-dark-1024x1024.png` (originally `android/assets/banner-square-1024x1024.png`)
- [x] Real on-headset privacy-scrubbed VR/MR demo MP4 (`holovoice-xr-showcase.mp4`, `1920×1080 @ 30fps`) attached to GitHub Release `v0.2.0` + `<1.8 MB` WebP preview now archived at `docs/media/archive/holovoice-xr-preview-v0.2.0-dark.webp`; the old dark trio is no longer embedded in the README first screen
- [x] `spacepro system preflight` (5/5 OK), `spatial-lint --strict` (68 files, 0/0), & zero-leak privacy audit passed

### T08 current light-UI store set (manifest: [`../store/ASSET_MANIFEST.md`](../store/ASSET_MANIFEST.md))

- [x] Asset manifest with 6 required `2560×1440` detail slots + 4 category shots, machine-checkable dimensions/count validator (`python3 store/validate_store.py`) and 18 unit tests
- [x] Old dark visuals archived out of active media paths; README visual section rewired to the current light start screen (`docs/media/caption-controls-headset.png`) and light phone companion (`docs/media/phone-companion-pairing.png`); all local links pass the docs audit
- [ ] `detail-01-pairing` … `detail-06-settings` — six `2560×1440` current light-UI detail images (pairing, multi-speaker anchoring, bilingual galgame, export, offline, settings): **真机待验**, shot in the T06 real-device window after T01/T02 land
- [ ] `cat-live-captions`, `cat-galgame`, `cat-full-space` category captures at target size: **真机待验** (empty-state and phone-companion category shots are already `ready`)
- [ ] After capture: set manifest rows to `ready`, run `python3 store/validate_store.py --strict` and `make audit`, privacy-scrub every image, and tick this list before contest/store submission
