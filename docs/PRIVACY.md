# HoloVoice XR 隐私政策 / Privacy Policy

> **草案状态 / Draft status（T07）**：本文件是 HoloVoice XR 中英双语隐私政策草案，供运营主体审阅定稿。文中以 `【…】` 标注的运营主体名称、联系邮箱与托管 URL 为必须替换的占位符；定稿并托管为公开可访问页面后，需把最终 URL 填入 `store/listing.zh-CN.md`、`store/listing.en.md` 与 `README.md` 的隐私章节。本草案描述的数据流与当前仓库代码一致（基点提交 `583c0a2`）。
>
> This is the bilingual (Chinese / English) privacy-policy draft for HoloVoice XR. Fields wrapped in `【…】` are placeholders for the legal operator name, privacy contact email and hosted URL that the operator must finalize. After the policy is published at a publicly reachable URL, put that URL into `store/listing.zh-CN.md`, `store/listing.en.md` and the Privacy section of `README.md`. The data flows described here match the repository code at base commit `583c0a2`.

---

## 中文

**版本 / Version**：草案 v0.1（2026-12-04）
**生效日期 / Effective date**：【定稿时填写，例如 2026-12-XX】
**运营主体 / Operator**：【运营主体法定名称（与 PICO 开发者账号主体一致）】
**隐私联系邮箱 / Privacy contact**：【privacy@your-domain，定稿前替换】
**政策托管地址 / Hosted URL**：【https://your-domain/privacy，托管后替换】

HoloVoice XR（以下简称「本应用」）是面向 PICO Space Pro 头显的实时语音字幕与双语翻译工具，以 MIT 许可证开源（仓库：<https://github.com/Boulea7/holovoice-xr>）。本政策说明我们处理哪些数据、为什么处理、数据经过哪些路径，以及你如何查看、导出和删除这些数据。

### 1. 我们处理的数据类别

| 数据类别 | 具体内容 | 用途 | 存储位置与保留 |
| --- | --- | --- | --- |
| 麦克风音频 | 16 kHz、16-bit PCM 实时音频流；默认采集源为 `UNPROCESSED`（必要时回退 `CAMCORDER`/`MIC`） | 实时语音识别、翻译、VAD 端点检测与声纹提取 | 仅在内存中实时处理；应用不录制、不保存音频文件；仅有约 1 秒的 PCM 重放环用于局域网断连后的短句补传，用完即覆盖 |
| 字幕与译文文本 | 识别出的原文、双语译文、说话人标签、时间戳、情绪/事件标签（如引擎提供） | 字幕显示、历史浏览、搜索与导出 | 头显端当前版本的转录历史仅保存在内存中，退出应用或进程结束后清除；通过系统文档选择器导出的 SRT/VTT/Markdown 文件由你保存到自选位置 |
| 声纹特征 | 192 维 CAM++ 声纹嵌入向量（数学特征，不是录音），以及你命名的说话人资料 | 区分「我」与对话者、多人字幕分人锚定 | 头显应用私有目录 `filesDir/holovoice_voiceprints.json`；`android:allowBackup="false"`，不参与系统云备份；直到你清除声纹、删除说话人或卸载应用 |
| 相机与空间追踪数据 | Camera2 以 320×240 低分辨率读取的相机帧（仅用于人脸位置与嘴部运动关联）、头显/眼部/手柄 6DoF 位姿、PICO 空间感知结果 | 把字幕卡锚定到说话人胸前上方、注视钉选与径向座次布局 | 全部在头显本地实时计算；不保存相机图像或视频，不上传相机帧与追踪数据 |
| 配对与访问凭据 | 六位一次性配对码（短时有效）、配对后换取的 Bearer 令牌 | 头显/手机与 Mac 守护进程之间的局域网鉴权 | 令牌保存在设备/电脑的私有存储中；配对码用后即失效 |
| 运行状态与诊断 | 引擎就绪状态、VAD 电平、连接状态、错误日志摘要 | 状态显示与故障排查 | 仅在本地界面与日志中；本应用不含分析 SDK、广告 SDK、崩溃上报或行为追踪 |

本应用不要求注册账号，不收集姓名、手机号、位置、通讯录等个人身份信息。说话人显示名由你自行输入。

### 2. 设备权限及其用途

| 权限 | 用途 | 说明与关闭方式 |
| --- | --- | --- |
| `RECORD_AUDIO`（麦克风） | 采集语音以生成字幕 | 仅在你点击「开始字幕」后采集；暂停字幕或退出应用即停止麦克风输入。可在 PICO 系统设置中撤销麦克风权限，撤销后应用显示权限恢复引导 |
| `FOREGROUND_SERVICE_MICROPHONE` | 以麦克风类型前台服务保持采集在长会议中不被系统杀死 | 服务仅在字幕运行期间存在，并显示常驻通知（`POST_NOTIFICATIONS`） |
| `CAMERA`（相机） | 人脸追踪以实现「字幕落在说话人下方」的空间锚定 | 可跳过；不授予相机权限时仍可使用底部跟随、注视钉选、径向座次等手动定位模式，字幕功能不受影响 |
| `POST_NOTIFICATIONS` | 显示麦克风前台服务与运行状态通知 | 可在系统设置中关闭通知 |
| `INTERNET`、`ACCESS_NETWORK_STATE`、`CHANGE_WIFI_MULTICAST_STATE` | 局域网 mDNS 发现、与 Mac 守护/云服务通信 | 端侧离线模式（Tier 1）不依赖网络；局域网发现仅在同一 Wi-Fi 内广播 |
| `com.picovr.permission.SPATIAL_DATA` | PICO 空间感知数据（位姿、追踪）用于空间字幕布局 | 仅本地处理 |
| `com.picovr.permission.EYE_TRACKING` | 注视射线与眼动交互（注视钉选等） | 仅本地处理；不使用时可不授予相关交互 |
| `com.picovr.permission.HAND_TRACKING` | 手部关节追踪（为后续捏合/拖拽空间交互预留） | 当前版本声明该权限；如对应交互未启用，不会采集手部数据 |

### 3. 数据经过的路径：端侧、局域网与云端

HoloVoice XR 提供四级算力路由，你可以在设置中选择；不同路径的数据流向不同：

1. **Tier 1 端侧离线（默认能力，零网络）**：语音识别（sherpa-onnx + VAD + 中英 ASR + SenseVoice）、CAM++ 声纹与可选的端侧翻译全部在头显本地运行。模型文件位于头显应用外部 files 目录，由仓库脚本下载并经 ADB 推送（当前方式），或在后续版本中通过应用内模型管理获取。此路径下音频与字幕不离开头显。
2. **Tier 2 Mac/PC 局域网守护**：可选地把音频送到你自己电脑上运行的 `holovoice-daemon`（Go）与 Python ASR/CAM++ worker。设备通过 mDNS 在同一局域网发现服务，或通过 ADB 反向隧道经回环地址连接；局域网模式使用六位配对码换取 Bearer 令牌。守护进程把字幕文本、说话人资料与声纹向量保存在你电脑上的 SQLite 数据库（默认 `~/.local/share/holovoice/holovoice.db`，可用环境变量改路径）；数据库不保存音频。局域网传输发生在你控制的同一网络内，请仅在可信的家庭或办公网络使用。
3. **Tier 3 手机伴侣**：你或对话者用手机浏览器打开守护进程提供的 `/companion` 页面（扫码或输入地址），手机浏览器采集麦克风音频并经局域网送到守护进程或头显，手机屏幕同步显示双语字幕。该页面零安装、无账号；手机端音频不经过 HoloVoice 的任何服务器。手机浏览器要求麦克风权限时由浏览器自身的权限机制管理。
4. **Tier 4 云端实时服务（仅在你主动配置时）**：当你选择 OpenAI Realtime、火山引擎豆包 SAUC 或 Deepgram 等云端识别，或配置云端翻译（OpenAI、豆包 Ark、DeepL 等）时，音频与/或字幕文本会发送到对应第三方服务商。API 密钥只从环境变量或 Android 私有存储读取，绝不硬编码在应用中、不通过日志或 HTTP 响应暴露。第三方对其收到的数据的处理受其各自隐私政策约束：
   - OpenAI：<https://openai.com/policies/privacy-policy/>
   - 火山引擎（豆包）：<https://www.volcengine.com/docs/6269/126469>（以官方最新隐私政策为准）
   - Deepgram：<https://deepgram.com/privacy>
   - DeepL：<https://www.deepl.com/privacy>

   本地翻译后端（在头显或 Mac 上运行的 HY-MT1.5-1.8B、Ollama、MLX、llama-server）不向外部发送数据。

HoloVoice XR 项目方不运营任何收集你语音或字幕的云服务；本应用没有内置的 HoloVoice 账户体系或项目方服务器。

### 4. 声纹与字幕数据的查看、导出和删除

- **头显声纹**：在「我的声纹」面板可查看已登记说话人、重命名、清除本人声纹；清除操作删除 `holovoice_voiceprints.json` 中的本人向量。卸载应用会删除全部应用私有数据（含声纹与设置），且因 `allowBackup="false"` 不会从系统备份恢复。
- **Mac 守护数据**：可通过鉴权后的 REST 接口清空字幕（`DELETE /api/v1/transcript`）或删除指定说话人及其声纹（`DELETE /api/v1/speakers/<id>`）；也可以直接停止守护并删除 SQLite 数据库文件。
- **导出**：头显端通过 Android 系统文档选择器把 SRT、WebVTT 或 Markdown 导出到你选择的位置（如文档目录、云盘）；Mac 守护支持 `GET /api/v1/transcript?format=srt|vtt|md` 导出。导出后的文件由你自行保管与删除。
- **云端数据**：若使用 Tier 4，数据删除与保留按对应服务商政策执行；你可以在服务商控制台删除数据或轮换/删除 API 密钥。

### 5. 模型与开源组件许可

- HoloVoice XR 应用代码以 MIT 许可证发布；本应用不捆绑大型模型或原生识别库，`*.aar`、`*.onnx`、`*.gguf` 等二进制不入库。
- 端侧识别基于 sherpa-onnx（Apache-2.0）与 ONNX Runtime（MIT）；VAD（TEN-VAD、Silero VAD v5）、X-ASR 中英流式模型、SenseVoice 多语种模型与 CAM++ 192 维声纹模型来自 sherpa-onnx 官方发布页，各模型的许可证与来源 URL 见 [`docs/OFFLINE_MODELS_AND_LATENCY.md`](./OFFLINE_MODELS_AND_LATENCY.md) 与上游发布说明。
- 可选的离线翻译模型 `HY-MT1.5-1.8B`（腾讯）适用 Tencent HY Community License；该许可对欧盟、英国、韩国等地区的分发/使用有地域限制。首次下载前应用/脚本会要求你确认已阅读许可并确认你的使用符合资格；国区发行不受该地域限制影响。
- 商店素材、文档中出现的第三方名称（PICO、OpenAI、Deepgram、DeepL、火山引擎等）归各自权利人所有。

### 6. 数据安全

- 头显端数据位于应用私有存储；配对与 API 令牌不写入日志。
- Mac 守护默认 `auth-mode=lan`：回环地址可信，非回环的局域网请求需要六位配对码换取的 Bearer 令牌。
- 云端密钥仅通过环境变量或设备私有存储提供；仓库的零泄漏审计（`make audit`）会扫描序列号、私网地址、令牌与私钥材料。
- 没有任何音频或字幕被发送给 HoloVoice 项目方；但局域网与云端路径的安全取决于你的网络环境与第三方服务，请妥善保管配对码与 API 密钥。

### 7. 未成年人

本应用是面向会议、无障碍与跨语言交流的生产力工具，不面向 14 周岁以下儿童主动提供服务。未成年人应在监护人指导下使用，并由监护人决定是否授予麦克风、相机权限及是否使用云端服务。

### 8. 政策更新

本政策可能随功能变化（例如应用内模型管理、新的导出格式或新的服务商）更新。更新后的版本会在仓库 `docs/PRIVACY.md` 与商店页面发布；涉及数据流向重大变化时，我们会在应用内或商店更新说明中提示。

### 9. 联系我们

对本政策或数据处理有任何问题、请求查阅/更正/删除你的数据，可通过以下方式联系：

- 隐私邮箱：【privacy@your-domain，定稿前替换】
- 开源仓库 Issue：<https://github.com/Boulea7/holovoice-xr/issues>
- 运营主体：【运营主体法定名称、地址（如商店审核要求）】

---

## English

**Version**: Draft v0.1 (2026-12-04)
**Effective date**: [to be filled at finalization]
**Operator**: [Legal entity name, must match the PICO developer account]
**Privacy contact email**: [privacy@your-domain — replace before submission]
**Hosted URL**: [https://your-domain/privacy — replace after hosting]

HoloVoice XR ("the App") is a real-time speech-caption and bilingual-translation tool for the PICO Space Pro headset, released as open source under the MIT License (<https://github.com/Boulea7/holovoice-xr>). This policy describes what data we process, why, the paths it travels, and how you can inspect, export and delete it.

### 1. Data categories we process

| Category | Details | Purpose | Storage and retention |
| --- | --- | --- | --- |
| Microphone audio | Live 16 kHz, 16-bit PCM streams; default source `UNPROCESSED` with `CAMCORDER`/`MIC` fallback | Speech recognition, translation, VAD endpointing and speaker embedding extraction | Processed in memory only; the App never records or saves audio files; an approximately 1-second PCM replay ring buffer is kept in memory for short failover after LAN reconnects and is overwritten |
| Captions and translations | Recognized text, bilingual translations, speaker tags, timestamps, emotion/event tags when the engine provides them | Caption display, history browsing, search and export | On-headset transcript history is currently memory-only and is cleared when the App exits or the process ends; SRT/VTT/Markdown exports are saved by you through the system document picker to a location you choose |
| Voiceprints | 192-dimension CAM++ speaker embeddings (mathematical vectors, not recordings) and speaker profiles you name | Distinguishing "me" from interlocutors and anchoring cards per speaker | App-private `filesDir/holovoice_voiceprints.json`; `android:allowBackup="false"` so it never joins system cloud backup; kept until you clear the voiceprint, remove the speaker, or uninstall the App |
| Camera and spatial tracking | Camera2 frames read at low resolution (320×240) for face position and mouth-motion correlation only; headset/eye/controller 6DoF poses; PICO spatial perception results | Anchoring bilingual caption cards below the active speaker, gaze pinning and radial seating layouts | Computed locally on the headset in real time; no camera images or video are saved and no camera frames or tracking data are uploaded |
| Pairing and credentials | Short-lived six-digit pairing codes; Bearer tokens exchanged after pairing | LAN authentication between the headset/phone and the Mac daemon | Tokens are stored in private storage on the device/computer; pairing codes expire after use |
| Operational state and diagnostics | Engine readiness, VAD levels, connection state, error-log summaries | Status display and troubleshooting | Local UI and logs only; the App includes no analytics SDK, advertising SDK, crash reporting or behavioral tracking |

The App does not require an account and does not collect your name, phone number, location or contacts. Speaker display names are entered by you.

### 2. Device permissions

| Permission | Purpose | Notes and how to disable |
| --- | --- | --- |
| `RECORD_AUDIO` (microphone) | Captures speech for captions | Capture starts only when you tap "Start captions"; pausing or leaving the App stops the microphone. Revoke it in PICO system settings and the App shows a recovery guide |
| `FOREGROUND_SERVICE_MICROPHONE` | Keeps capture alive during long meetings via a microphone-type foreground service | The service exists only while captions run and shows a persistent notification (`POST_NOTIFICATIONS`) |
| `CAMERA` | Face tracking for "captions under the speaker" spatial anchoring | Optional; without it you can still use bottom-follow, gaze-pin and radial-seat manual placement; captions keep working |
| `POST_NOTIFICATIONS` | Foreground-service and status notifications | Can be disabled in system settings |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | LAN mDNS discovery and communication with the Mac daemon or cloud services | Tier 1 on-device offline mode needs no network; LAN discovery stays within the same Wi-Fi |
| `com.picovr.permission.SPATIAL_DATA` | PICO spatial perception (poses, tracking) for spatial layout | Processed on-device only |
| `com.picovr.permission.EYE_TRACKING` | Gaze ray and eye interaction (gaze pinning) | On-device only |
| `com.picovr.permission.HAND_TRACKING` | Hand-joint tracking reserved for future pinch/drag spatial interaction | Declared in the current version; no hand data is collected when the interaction is not enabled |

### 3. Data paths: on-device, LAN and cloud

HoloVoice XR offers four compute tiers selectable in settings; each has a different data flow:

1. **Tier 1 On-Device Offline (default capability, zero network)**: ASR (sherpa-onnx with VAD, bilingual ZH/EN models and SenseVoice), CAM++ voiceprints and optional on-device translation run entirely on the headset. Models live in the headset's external files directory, pushed by the repository script over ADB (current method) or obtained through in-app model management in a later release. Audio and captions never leave the headset on this path.
2. **Tier 2 Mac/PC LAN offload (optional)**: Audio may be sent to a `holovoice-daemon` (Go) plus the Python ASR/CAM++ worker running on your own computer. Devices discover the service via mDNS on the same LAN or connect through an ADB reverse tunnel over loopback; LAN mode exchanges a six-digit pairing code for a Bearer token. The daemon stores transcript text, speaker profiles and voiceprint vectors in a SQLite database on your computer (default `~/.local/share/holovoice/holovoice.db`, overridable via environment variable); the database stores no audio. LAN traffic stays inside the network you control; use it only on trusted home or office networks.
3. **Tier 3 Phone Companion**: A phone used by you or an interlocutor opens the daemon-served `/companion` page (scan a QR code or open the address), captures microphone audio in the phone browser and streams it over LAN to the daemon or headset while mirroring bilingual captions on the phone. The page is zero-install and account-free; phone audio never passes through any HoloVoice-operated server. The phone browser's own permission mechanism governs microphone access.
4. **Tier 4 Cloud realtime services (only when you actively configure them)**: When you choose OpenAI Realtime, Volcengine Doubao SAUC or Deepgram for recognition, or cloud translation (OpenAI, Doubao Ark, DeepL, etc.), audio and/or caption text is sent to the corresponding third party. API keys are read only from environment variables or Android private storage; they are never hardcoded and never exposed in logs or HTTP responses. Those providers' handling of received data is governed by their own privacy policies:
   - OpenAI: <https://openai.com/policies/privacy-policy/>
   - Volcengine (Doubao): <https://www.volcengine.com/docs/6269/126469> (latest official policy prevails)
   - Deepgram: <https://deepgram.com/privacy>
   - DeepL: <https://www.deepl.com/privacy>

   Local translation backends (HY-MT1.5-1.8B, Ollama, MLX or llama-server running on the headset or Mac) send no data externally.

The HoloVoice XR project operates no cloud service that collects your speech or captions; the App has no HoloVoice account system and no project-operated server.

### 4. Viewing, exporting and deleting voiceprints and captions

- **Headset voiceprints**: The "My voiceprint" panel lists enrolled speakers, lets you rename them and clear your own voiceprint; clearing removes your vector from `holovoice_voiceprints.json`. Uninstalling the App deletes all app-private data (including voiceprints and settings), and `allowBackup="false"` prevents restoration from system backup.
- **Mac daemon data**: Authenticated REST endpoints can clear transcripts (`DELETE /api/v1/transcript`) or delete a speaker and its voiceprint (`DELETE /api/v1/speakers/<id>`); you can also stop the daemon and delete the SQLite database file directly.
- **Export**: The headset exports SRT, WebVTT or Markdown through the Android system document picker to a location you choose (Documents, cloud drive, etc.); the Mac daemon supports `GET /api/v1/transcript?format=srt|vtt|md`. Exported files are yours to keep and delete.
- **Cloud data**: On Tier 4, retention and deletion follow the relevant provider's policy; delete data or rotate/remove API keys in the provider console.

### 5. Model and open-source licenses

- HoloVoice XR application code is released under the MIT License; the App does not bundle large models or native recognition libraries, and `*.aar`, `*.onnx` and `*.gguf` binaries are never committed to the repository.
- On-device recognition builds on sherpa-onnx (Apache-2.0) and ONNX Runtime (MIT); the TEN-VAD/Silero VAD v5 models, the X-ASR bilingual streaming model, SenseVoice multilingual model and the 192-dim CAM++ model are published via the official sherpa-onnx releases. Source URLs and model licenses are listed in [`docs/OFFLINE_MODELS_AND_LATENCY.md`](./OFFLINE_MODELS_AND_LATENCY.md) and the upstream release notes.
- The optional offline translation model `HY-MT1.5-1.8B` (Tencent) is governed by the Tencent HY Community License, which imposes distribution/use restrictions for the European Union, the United Kingdom and South Korea. Before first download, the script/App asks you to confirm you have read the license and that your use is eligible; the China-region release is not affected by that territorial restriction.
- Third-party names (PICO, OpenAI, Deepgram, DeepL, Volcengine, etc.) belong to their respective owners.

### 6. Data security

- On-headset data lives in app-private storage; pairing codes and API tokens are never written to logs.
- The Mac daemon defaults to `auth-mode=lan`: loopback is trusted, while non-loopback LAN requests require a Bearer token exchanged from a six-digit pairing code.
- Cloud keys are supplied only through environment variables or device private storage; the repository's zero-leak audit (`make audit`) scans for hardware serials, private addresses, tokens and private-key material.
- No audio or captions are sent to the HoloVoice project; the security of LAN and cloud paths depends on your network and the third-party services. Keep pairing codes and API keys safe.

### 7. Children

The App is a productivity, accessibility and cross-language communication tool and is not directed at children under 14. Minors should use it under guardian guidance, and guardians decide whether to grant microphone/camera permissions and whether to use cloud services.

### 8. Policy changes

This policy may change as features evolve (for example in-app model management, new export formats or new providers). Updated versions are published at `docs/PRIVACY.md` in the repository and on the store listing; for material changes to data flows we will note the change in the App or release notes.

### 9. Contact

For questions about this policy or to exercise access/correction/deletion rights:

- Privacy email: [privacy@your-domain — replace before finalization]
- Repository issues: <https://github.com/Boulea7/holovoice-xr/issues>
- Operator: [Legal entity name and address if required by the store review]
