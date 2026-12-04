# HoloVoice XR — PICO Store Listing Draft (English / Global)

> Purpose: draft store fields for the HoloVoice XR listing in the PICO developer console (T07 deliverable). Values wrapped in `【…】` are placeholders the operator must replace before submission (legal entity, privacy URL, contact email). Field keys mirror [`listing.zh-CN.md`](./listing.zh-CN.md) one-to-one; `store/validate_store.py` checks bilingual key parity. Asset specs and the capture checklist live in `ASSET_MANIFEST.md` (T08); the privacy policy is [`../docs/PRIVACY.md`](../docs/PRIVACY.md) and hosting steps are in [`PRIVACY_HOSTING.md`](./PRIVACY_HOSTING.md).
>
> Compliance note: this draft describes only shipped capabilities. The T01/T02 multi-speaker anchored galgame cards and the six T08 detail images are gated on the T06 real-device acceptance; final evidence and assets must be in place before submission. Models are downloaded and pushed to the headset via the documented script plus ADB today (see [`../docs/OFFLINE_MODELS_AND_LATENCY.md`](../docs/OFFLINE_MODELS_AND_LATENCY.md)); in-app model management arrives in a later release.

## Field sheet

| Key | Field | Value |
| --- | --- | --- |
| `app_name` | App name | HoloVoice XR |
| `subtitle` | Tagline (one line) | Spatial speaker-anchored live captions and bilingual translation |
| `short_description` | Short store description | When someone walks up and talks, bilingual captions land right below them on your PICO Space Pro. On-device offline recognition, 192-dim voiceprints, Mac LAN offload and a phone companion mic optional. |
| `full_description` | Full description | See "Store copy" below |
| `keywords` | Keywords (comma-separated) | live captions, speech to text, bilingual translation, meeting transcript, accessibility, spatial computing, PICO, offline ASR, speaker diarization, voiceprint |
| `category` | Category | Productivity / Tools |
| `pricing` | Price | Free (open source MIT; no in-app purchases, no subscription) |
| `privacy_url` | Privacy policy URL | `【https://your-domain/privacy — replace after hosting docs/PRIVACY.md】` |
| `support_url` | Support URL | https://github.com/Boulea7/holovoice-xr/issues |
| `repository_url` | Open-source repository | https://github.com/Boulea7/holovoice-xr |
| `contact_email` | Contact email | `【privacy@your-domain】` |
| `operator_name` | Operator / legal entity | `【Legal name matching the PICO developer account】` |
| `permission_summary` | Permission notes (for review) | Microphone: real-time transcription (capture starts only on Start captions and can stop anytime); Camera: face tracking for spatial caption anchoring (optional, manual placement available); Spatial/eye tracking: on-device poses and gaze interaction; Notifications: microphone foreground-service status; Network: LAN pairing and optional cloud services. No account, no ads, no analytics SDK. |
| `data_collection_summary` | Data collection statement | On-device mode keeps audio and captions on the headset; voiceprints are 192-dim vectors in app-private storage excluded from backup; the optional Mac LAN daemon stores transcripts and voiceprints in the user's own computer; audio/text is sent to third-party cloud providers only when the user actively configures them. See the privacy policy. |
| `release_notes` | Release notes (current v0.2.0 package) | On-device sherpa-onnx bilingual ZH/EN ASR with SenseVoice second pass and CAM++ 192-dim speaker diarization; four-tier compute routing (on-device / Mac LAN / phone companion / cloud); full-space speaker anchoring with four placement modes; SRT/VTT/Markdown export via the system document picker; bilingual zh/en UI; light Cloud Crystal visual language. |
| `content_rating` | Content rating | All ages (no violence, sexual content, gambling or public UGC; caption content comes from speech in the user's own environment) |
| `assets_required` | Required assets | 1024×1024 icon (shipped in APK); six 2560×1440 detail images (pairing, multi-speaker anchoring, bilingual dialogue, export, offline, settings); four category shots (empty state / live captions / dialogue performance / full space); list and status in `ASSET_MANIFEST.md` |
| `model_distribution_note` | Model distribution note | The ~315 MB recognition models and 38 MB native runtime are not bundled; they are downloaded and pushed via the documented script; in-app model download management is a later capability; the HY-MT1.5-1.8B translation model license restricts the EU, UK and South Korea. |

## Store copy

### One-line pitch

HoloVoice XR turns conversations around you into bilingual captions anchored below the speaker, designed for the PICO Space Pro spatial display.

### What it does

- **People walk up; captions stick to them**: Full Space mode correlates Camera2 face tracking with voice activity and anchors a bilingual caption card at the active speaker's upper chest. Four placement modes — face tracking, gaze pin, radial seating and bottom follow — with One-Euro smoothing and a dead zone to suppress anchor jitter.
- **Bilingual and offline**: The headset ships a pinned sherpa-onnx static native runtime (arm64-v8a only, 16 KB ELF aligned) with TEN-VAD/Silero endpointing, the X-ASR 480 ms streaming ZH-EN model and SenseVoice multilingual second-pass refinement; an optional CAM++ 192-dim voiceprint separates "me" from interlocutors. Once models are in place, transcription works in airplane mode.
- **Four compute tiers**: Tier 1 fully on-device offline; Tier 2 a Mac/PC LAN daemon (Go plus Python worker, mDNS discovery, six-digit pairing, Bearer auth, SQLite persistence); Tier 3 a zero-install phone-browser companion mic that sits on the table and mirrors bilingual captions; Tier 4 optional OpenAI Realtime, Volcengine Doubao or Deepgram recognition and multiple translation backends.
- **Meetings and export**: A detached transcript window with search, filters and speaker rename; export to SRT, WebVTT or Markdown through the Android system document picker; the Dialogue view offers a typewriter performance, speaker color badges, bilingual lines and favorite quotes.
- **Privacy first**: The default audio source is `UNPROCESSED` so communication beamforming does not cancel voices of people in front of you; no account, no ads and no analytics SDK; `allowBackup=false`; voiceprints can be cleared in-app and uninstall removes all data. See the privacy policy for details.
- **Bilingual UI**: Follows system language with Simplified Chinese and English resources; light Cloud Crystal glass styling built with PICO OS 6 Spatial Compose.

### Requirements

1. PICO Space Pro (PICO OS 6), arm64-v8a.
2. On-device offline recognition requires running `scripts/push-offline-models.sh` to download and push the models (~315 MB) to the headset first; when models are missing the app shows an explicit missing-state guide.
3. Mac LAN compute requires the HoloVoice daemon on the same Wi-Fi; cloud capabilities require your own provider credentials.
4. Camera permission is optional and used only for spatial anchoring; microphone permission is required for captioning.

### Open source

HoloVoice XR is fully open source under the MIT License (Go daemon, Python worker, Kotlin Compose headset app, React web client); audits and contributions are welcome.

---

*This field draft was produced by partition D (T07). Before submission: replace every placeholder, complete operator and compliance review, host the privacy policy URL, and add the T06 real-device assets listed in `ASSET_MANIFEST.md`.*
