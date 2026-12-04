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

> **Model provisioning paths.** The scripted ADB path below is the supported v0.2.0 path and needs no in-app download UI. An in-app model manager (model manifest, resumable download with checksum verification, license confirmation, extraction into the app external files directory, self-contained `ModelSetupScreen`) is planned in the offline-model workstream; once shipped, the headset onboarding/settings entry drives the same verified files and this script remains the advanced and CI path. The offline translation model follows the same download-and-license flow.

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
spacepro captions enroll --name "Me" --capture-mic --duration-ms 3000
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
| **Mac external USB mic goes silent after PICO Connect reconnect / sleep** | `ps_server` switches the CoreAudio default input to the PICO virtual mic and may hardware-mute the physical USB mic | Install the KIT CoreAudio guard: `spacepro mac audio-guard install --prefer-mic "<Physical Mic Name>" --fix-pico-settings --confirm`; verify with `spacepro mac audio-guard status` (see §8) |
| **Daemon is gone after login, reboot or crash** | The manual Playbook B terminal process is not supervised | Install a user LaunchAgent per §7 (or the repository installer once `scripts/install-launchagent.sh` lands) and check `launchctl print gui/$(id -u)/dev.holovoice.daemon` |

---

## 7. Long-Running Daemon with a User LaunchAgent (macOS)

For daily use and the 30-minute stability acceptance, run the Go daemon as a user-level LaunchAgent so it starts at login and is restarted after a crash. The Python ASR/CAM++ worker (`engine/local_asr/worker.py`, `:9489`/`:9490`) is a separate process; start it in a terminal (Playbook B Step 1) or wrap it with its own agent. The repository is adding a canonical `deploy/holovoice-daemon.plist` and `scripts/install-launchagent.sh` (with worker dependency checks and log handling); prefer that installer once merged. The manual recipe below works on the current tree.

```bash
mkdir -p "$HOME/Library/Logs/holovoice"
# Build the daemon once (run this block from the clone root)
(cd engine && go build -o holovoice-daemon ./cmd/holovoice-daemon)
REPO_ROOT="$(pwd)"

cat > "$HOME/Library/LaunchAgents/dev.holovoice.daemon.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>dev.holovoice.daemon</string>
  <key>ProgramArguments</key>
  <array>
    <string>${REPO_ROOT}/engine/holovoice-daemon</string>
    <string>--provider</string><string>local</string>
    <string>--listen</string><string>0.0.0.0:9488</string>
    <string>--local-asr-url</string><string>ws://127.0.0.1:9490/ws/asr</string>
    <string>--local-asr-http-url</string><string>http://127.0.0.1:9489</string>
    <string>--auth-mode</string><string>lan</string>
    <string>--translator</string><string>auto</string>
    <string>--target-lang</string><string>en</string>
  </array>
  <key>WorkingDirectory</key><string>${REPO_ROOT}/engine</string>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>${HOME}/Library/Logs/holovoice/daemon.log</string>
  <key>StandardErrorPath</key><string>${HOME}/Library/Logs/holovoice/daemon.err.log</string>
</dict>
</plist>
PLIST
# Lint, then load and verify:
plutil -lint "$HOME/Library/LaunchAgents/dev.holovoice.daemon.plist"
launchctl bootstrap gui/$(id -u) "$HOME/Library/LaunchAgents/dev.holovoice.daemon.plist"
launchctl kickstart -k gui/$(id -u)/dev.holovoice.daemon
curl -sS http://127.0.0.1:9488/api/v1/health
tail -f "$HOME/Library/Logs/holovoice/daemon.err.log"
```

Manage the agent:

```bash
launchctl print gui/$(id -u)/dev.holovoice.daemon | head -20   # state, PID, last exit
launchctl kickstart -k gui/$(id -u)/dev.holovoice.daemon         # restart
launchctl bootout gui/$(id -u)/dev.holovoice.daemon             # stop and unload
```

Rules from the machine collaboration policy: verify the existing daemon/worker processes and ports (`lsof -nP -iTCP:9488 -sTCP:LISTEN`, `lsof -nP -iTCP:9489 -sTCP:LISTEN`, `lsof -nP -iTCP:9490 -sTCP:LISTEN`) before loading the agent so you do not start a second writer on the same port; do not stop a daemon that an active acceptance session is using.

---

## 8. Microphone Coexistence and Mac Audio Guard

HoloVoice's microphone boundary (verified in code):

- On the headset, capture runs through one `AudioRecord` inside the `microphone`-type foreground service (`HoloVoiceAudioService`); captioning and voiceprint enrollment are mutually exclusive — enrollment uses the same capture boundary and caption streaming is paused while enrolling. The app never plays captured audio back and has no synthetic audio fallback.
- The default source is `UNPROCESSED` with `CAMCORDER` then `MIC` fallback, so the headset's communication beamforming does not cancel a conversation partner standing in front of the wearer.
- The headset shows the capture state with the `收音中` pill and RMS level bar; the persistent foreground-service notification is required by Android 16. A dedicated AudioFocus/preemption state machine and microphone status capsule are planned follow-up work; during the real-device acceptance window, manually avoid running another headset microphone app at the same time and confirm the wearer's own voice is never routed to the headset speakers.

When the Mac is part of the session (Tier 2 daemon, Python worker, or PICO Connect streaming), protect the Mac input device with the pico-space-pro-kit audio guard. PICO Connect's `ps_server` can hijack the CoreAudio default input to the "PICO Virtual Microphone" and hardware-mute an external USB microphone on USB replug, wireless reconnect, sleep/wake or session rebuild:

```bash
# Read-only checks (safe during a session): guard state, default input, mute flags
spacepro mac audio-guard status
spacepro mac audio-guard audit

# Install the zero-polling CoreAudio event guard (user LaunchAgent) and fix PICO settings
spacepro mac audio-guard install --prefer-mic "<Your Physical Mic Name>" --fix-pico-settings --confirm

# Remove it if needed (use the label printed by audit/status)
spacepro mac audio-guard uninstall --label <guard-label> --confirm
```

Pre-session microphone checklist for a real-device acceptance or release-signing run:

1. Headset: grant `RECORD_AUDIO` (and `CAMERA` for anchoring); start captions and confirm the level bar moves with real speech; speak a short phrase and confirm captions appear with no local audio playback.
2. Mac: `spacepro mac audio-guard status` reports the guard loaded and the preferred physical input unmuted; `curl -sS http://127.0.0.1:9488/api/v1/health` reports the daemon and worker ready.
3. Phone companion: for a remote phone over the internet, use an HTTPS-trusted companion address and grant the browser microphone; LAN HTTP is sufficient for pairing and caption reading on the same Wi-Fi.
4. Coexistence with conference software (Feishu/Lark, Zoom, etc.) on the Mac or headset is a human real-device acceptance item: confirm both sides can capture and that HoloVoice does not抢占 the active input or play back the wearer's voice.
