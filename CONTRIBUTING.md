# Contributing to HoloVoice XR

Use the [setup guide](README.md) for the model download, Python virtual environment and web dependencies. Run checks from the repository root with the worker environment activated for Python tests. Pick the checks that cover your change.

| Area | Starting point | Checks |
| --- | --- | --- |
| PICO headset | [Controller](android/app/src/main/kotlin/dev/holovoice/xr/state/HoloVoiceController.kt) and [UI](android/app/src/main/kotlin/dev/holovoice/xr/ui/HoloVoiceMainWindow.kt) | JDK 21, Android SDK 35, static AAR, then `make test-android build-android` |
| Daemon | [Go entry point](engine/cmd/holovoice-daemon/main.go) and [API](engine/internal/api) | Go 1.24 with race detector support, `make test-engine` |
| Speech worker | [Worker](engine/local_asr/worker.py) and [tests](engine/local_asr/tests) | Python 3.12, `make test-python` |
| WebSpatial | [Client](web/src/engine/daemonClient.ts) and [strings](web/src/i18n.ts) | Node.js 22, `(cd web && npm ci)`, then `make test-web build-web` |

For native packaging changes, run the following with Android Build Tools 35 on PATH after building. [CI](.github/workflows/ci.yml) checks ELF load segments separately from APK alignment.

```bash
zipalign -c -P 16 4 android/app/build/outputs/apk/debug/app-debug.apk
zipalign -c -P 16 4 android/app/build/outputs/apk/release/app-release-unsigned.apk
```

For protocol changes, compare the daemon, headset and web client against the [wire contract](docs/PROTOCOL_AND_PROVIDERS.md). For captions, report the input language, selected provider, translation setting and whether partial text settled into a final segment. For tracking, describe what happens when camera access is unavailable.

Include the commands run, outcomes and any untested hardware paths in the PR. Keep translated setup steps in sync. Run `make audit` and inspect screenshots for faces, transcripts, QR codes, pairing details and addresses. Leave model archives, AARs, voiceprints and credentials out of Git. See the [MIT license](LICENSE).
