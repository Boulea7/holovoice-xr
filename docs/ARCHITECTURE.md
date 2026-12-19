# Audio paths and spatial placement

[Setup](../README.md) · [Protocol](PROTOCOL_AND_PROVIDERS.md) · [Models and latency](OFFLINE_MODELS_AND_LATENCY.md)

```mermaid
flowchart LR
    subgraph Input["Audio & Perception Input / 真实声学与空间感知"]
        MIC["Space Pro AudioRecord\n16kHz PCM16 UNPROCESSED/CAMCORDER\nHoloVoiceAudioService (FGS Mic)"]
        PHONE["Phone Companion Browser\nGET /companion?code=... (Zero-Install)\nor Direct WS :9490/ws/companion"]
        PERC["PICO OS 6 Perception\nCamera2/SpatialML Cranium + jawOpen\nHMD / Eye / 6DoF Controller Tracking"]
    end

    subgraph Tier1["Tier 1: On-Device Offline (Local ASR) / 离线端侧"]
        SHERPA["sherpa-onnx v2.0.3 Static AAR (ARM64)\nTEN-VAD -> X-ASR 480ms -> SenseVoiceSmall\n+ 192-dim CAM++ (VoiceprintStore)"]
        MT1["ClausePrefixTranslator (GMS-Free)\nOptional HY-MT1.5-1.8B (:8080)\nOllama / MLX / OpenAI / Doubao / DeepL"]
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

## On the headset

The [Android app](../android/app/build.gradle.kts) targets ARM64 and uses PICO Spatial Compose 6.3.4. The download script puts the static sherpa-onnx 2.0.3 AAR under `android/app/libs/` and caches models in `~/.cache/holovoice-models/`. The app looks for models under its own external files directory. Debug and release builds have different application IDs.

- **Capture.** HoloVoiceAudioService uses a foreground microphone service. Unprocessed audio helps retain voices in front of the wearer. The capture path can fall back to CAMCORDER and MIC.
- **Speaker matching.** Enrollment collects at least 2.5 seconds of speech. The headset stores voiceprints in `filesDir/holovoice_voiceprints.json`. The desktop daemon uses SQLite. Keep those files and transcript exports private.
- **Placement.** [SpatialAnchorEngine](../android/app/src/main/kotlin/dev/holovoice/xr/spatial/SpatialAnchorEngine.kt) offsets captions 0.32 m below the eye line so jaw movement has less effect on the card. Capture-time pose registration, a 3D One Euro filter and a 2 cm dead zone reduce jitter. Lip motion and speech activity help associate a face with a speaker. When tracking is unavailable, pin a card, select a seat or use the peripheral HUD.
- **Translation.** ClausePrefixTranslator commits completed clauses while the current clause develops. A local translator on the headset can run without Google services. A server on a computer still needs a connection to that computer.
- **Failover.** One second of 16 kHz PCM16 is 32,000 bytes in mono or 64,000 bytes in stereo. Keep offline models installed for fallback. Longer interruptions can lose speech.

## Connecting a headset or phone

The [desktop example](../README.md) binds the Go daemon to loopback. For a connected headset you can keep that binding and use ADB reverse on the selected device.

```bash
adb -s "$serial" reverse tcp:9488 tcp:9488
```

For discovery on a trusted LAN, replace `--listen 127.0.0.1:9488 --no-mdns` with `--listen :9488` in the daemon command. Keep the Python worker on loopback. The daemon advertises `_holovoice._tcp` and requires Bearer authentication on LAN by default. Request a short-lived pairing code locally.

```bash
curl -fsS -X POST http://127.0.0.1:9488/api/v1/pair/start
```

Enter the code on the headset or open the returned companion path on the phone using the daemon's LAN address. Each claim needs a fresh code. Keep the QR, code and address out of shared captures. Some browsers require a secure context for microphone access and may block capture over plain LAN HTTP. The phone supplies audio tagged `interlocutor_mic`. The direct headset receiver uses port 9490 on the headset, separate from the Python worker's port 9490 on the computer.

## Choosing providers

The [Go daemon](../engine/cmd/holovoice-daemon/main.go) selects recognition and translation independently. Set credentials privately in the environment before launch.

| Recognition flag | Environment | Model or resource example |
| --- | --- | --- |
| `--provider local` | [Python worker](../engine/local_asr/README.md) | sherpa-onnx, MLX Whisper, faster-whisper or whisper.cpp |
| `--provider openai` | `OPENAI_API_KEY` | `OPENAI_TRANSCRIBE_MODEL=gpt-4o-transcribe` |
| `--provider doubao` | `DOUBAO_API_KEY` or `DOUBAO_APP_KEY` and `DOUBAO_ACCESS_KEY` | `DOUBAO_RESOURCE_ID=volc.seedasr.sauc.duration` |
| `--provider deepgram` | `DEEPGRAM_API_KEY` | `DEEPGRAM_MODEL=nova-3` |

For a compatible local service, replace `--translator none` with `--translator local --target-lang en` and set `HOLOVOICE_TRANSLATE_URL` to `http://127.0.0.1:8080/v1/chat/completions` and `HOLOVOICE_TRANSLATE_MODEL` to the server's model name. Other choices include `auto`, `ollama`, `mlx`, `openai`, `doubao` and `deepl`.

The optional [pico-space-pro-kit](https://github.com/Boulea7/pico-space-pro-kit) supplies the separate `spacepro` CLI. Its companion commands include `spacepro captions speakers --json` and `spacepro offline tunnel --profile holovoice`.
