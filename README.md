# HoloVoice XR

[简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [Русский](README.ru.md)

Live mixed-reality captions for PICO Space Pro. Follow the speaker in Spatial MR, read both languages in Dialogue, or open Transcript in a separate window and export SRT, WebVTT or Markdown.

![Headset capture](docs/media/holovoice-xr-preview.webp)

[Video and APKs · v0.2.0](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0) · [Releases](https://github.com/Boulea7/holovoice-xr/releases) · [MIT](LICENSE)

## First captions on the headset

**Speech recognition runs offline after setup. Translation requires a separate service. Start with original speech only.**

Use JDK 21, Android SDK 35, ADB, Bash, curl and tar. From the repository root, replace `SERIAL` with the headset ID shown by `adb devices`. If you already installed the debug APK, skip the Gradle and install commands.

```bash
adb devices
serial="SERIAL"
./scripts/push-offline-models.sh --with-aar --download-only
(cd android && ./gradlew :app:assembleDebug)
adb -s "$serial" install -r android/app/build/outputs/apk/debug/app-debug.apk
./scripts/push-offline-models.sh --serial "$serial" --package dev.holovoice.xr.debug
```

Allow microphone access, select **On-Device** and **Original Only**, then turn on the mic. Say a short sentence in English or Mandarin and pause. Check that the final caption matches your words. Repeat with Wi-Fi off.

If you see **Offline Models Missing**, check the package name and reopen the app after copying the models. For a signed release build use `dev.holovoice.xr`. The camera is optional. With it off, use Gaze-Pin or the radial seat map to position cards.

| On-Device | Phone Mic |
| --- | --- |
| ![On-Device](docs/media/holovoice-xr-poster.png) | ![Phone Mic](docs/media/holovoice-xr-qr-poster.png) |

## Where audio and text go

The headset processes 16 kHz audio with TEN-VAD or Silero, X-ASR for streaming recognition, SenseVoice for refinement and CAM++ for 192-dimensional speaker embeddings. Use **My Voice** to enroll your voice.

For offline bilingual captions, run a compatible translator such as HY-MT1.5-1.8B on the headset at `127.0.0.1:8080`. The following prints setup instructions and may download missing speech models. It does not install the translator.

```bash
./scripts/push-offline-models.sh --download-only --with-hymt-info
```

For **Mac LAN**, see the pairing guide below. **Phone Mic** uses a phone as the audio source and needs browser microphone access. Cloud recognition sends audio to the selected provider. A remote translator also receives text. The one-second replay buffer can only recover recent audio after a disconnect.

## Try the desktop service

After the model download, run these blocks in separate terminals from the repository root with Python 3.12, Go 1.24 and Node.js 22. The example keeps recognition local and disables translation.

```bash
cd engine/local_asr
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements.txt
python worker.py --backend auto --model-dir ~/.cache/holovoice-models --http-port 9489 --ws-port 9490
```

```bash
cd engine
go run ./cmd/holovoice-daemon --provider local --listen 127.0.0.1:9488 --no-mdns \
  --local-asr-url ws://127.0.0.1:9490/ws/asr \
  --local-asr-http-url http://127.0.0.1:9489 --translator none
```

```bash
curl -fsS http://127.0.0.1:9488/api/v1/health
cd web && npm ci && npm run dev
```

Check for `ok: true` and `provider: local`, then open the Vite URL (usually `http://127.0.0.1:5176`) and test the mic. The health response alone only confirms the daemon.

## Further reading

- [Models and latency](docs/OFFLINE_MODELS_AND_LATENCY.md) · [Desktop worker](engine/local_asr/README.md)
- [Architecture and deployment](docs/ARCHITECTURE.md) · [Pairing and providers](docs/PROTOCOL_AND_PROVIDERS.md)
- [Contributing](CONTRIBUTING.md) · [CI](.github/workflows/ci.yml) · [Agent Skill](skills/holovoice/SKILL.md) · [PICO Space Program 2026](docs/CONTEST_SUBMISSION_KIT.md)
- Related projects · [pico-space-pro-kit](https://github.com/Boulea7/pico-space-pro-kit) · [netsight-mr](https://github.com/Boulea7/netsight-mr) · [gazedrop-xr](https://github.com/Boulea7/gazedrop-xr)
