# HoloVoice XR 分区迭代集成 PR 说明 / Zone Iteration Integration PR Description

- 集成分支 / Integration branch: `claude/hv-xr-iterate`（worktree `_wt/holovoice/integrate`）
- 集成基点 / Integration base: `583c0a2`（`feat/headset-caption-controls`，即 PR #1 当前头 `4b3400c` 之后的本机提交）
- 合流分区 / Merged zones: `claude/hv-xr-A` … `claude/hv-xr-E`（分区 F 跨端 Web/工具链在套件仓库，本轮不做）
- 日期 / Date: 2026-12-04
- 状态 / Status: 本地集成、测试与文档已完成；按规则**未推送、未建标签、未做任何 GitHub 写操作** / Local integration, tests and docs complete; per the integration rules nothing was pushed, tagged, or written to GitHub.

---

## 1. 本次集成做了什么 / What this integration does

本轮把五个并行分区的 HoloVoice XR 迭代成果（待办表 A–E 区，共 26 项完成、6 项按边界跳过）按 A→B→C→D→E 顺序合流到一条集成分支，并读完各分区 `docs/iterate/contracts/` 的跨分区契约，在集成分支上补齐了所有可在本仓实现的接缝，最后跑通全量测试、生成夹具截图并写成本说明。

This round merges the five parallel zone branches (A–E of the iteration backlog; 26 tasks done, 6 skipped by boundary) into one integration branch in A→B→C→D→E order, reads every cross-zone contract under `docs/iterate/contracts/`, implements every seam that can be closed in this repository, runs the full test suite, produces fixture screenshots, and writes this description.

### 1.1 分区合流与冲突处理 / Zone merges and conflict handling

| 顺序 / Order | 合并提交 / Merge commit | 结果 / Result |
| --- | --- | --- |
| A（头显 Android 体验批次） | `3c52122` `merge zone A` | 干净合并 / clean |
| B（Go 守护、协议、LAN 策略、发布脚本） | `44fbb31` `merge zone B` | 干净合并；A 早先 cherry-pick 的 T03 与 B 原提交内容逐字节一致，重复文件由三方合并自动收敛 / clean; A's cherry-picked T03 is byte-identical to B's original |
| C（端侧 ASR 接口 + 应用内模型供给） | `5ef21e2` `merge zone C` | 干净合并；A cherry-pick 的 T24 与 C 原提交逐字节一致 / clean; A's cherry-picked T24 is byte-identical to C's |
| D（隐私政策、商店素材、文档） | `4968871` `merge zone D` | 干净合并 / clean |
| E（签名、CI、真机验收、PR 治理） | `3bea475` `merge zone E` | 干净合并 / clean |

五次 `--no-ff` 合并**没有产生任何冲突标记**：跨分区重叠只有两处 cherry-pick 重复任务（T03 在 A/B、T24 在 A/C），对应文件 blob 哈希完全相同；其余文件范围按分区契约互不重叠。所有分区提交（含重复的 T03/T24 原始提交与 cherry-pick）均保留在历史中，没有丢提交。合并后工作树与各分区自检基线一致。

All five `--no-ff` merges completed with **zero conflict markers**: the only cross-zone overlaps were the two cherry-picked duplicate tasks (T03 in A/B, T24 in A/C) whose file blobs are identical, and all other file ranges are disjoint by the zone contracts. Every zone commit is preserved.

### 1.2 各分区交付内容 / Zone deliverables

- **A（12 项）**：T01 Galgame 打字机/名牌/后台锚定卡；T02 活跃说话人面部轨道映射与多锚定卡；T09 三步首启引导与权限拒绝恢复卡；T10 六组分组设置页与真实开关；T11 字幕外观/无障碍设置持久化；T12 浅色主题清扫与回归守卫；T13 配对 QR 可信 LAN 基址与五态规划；T14 常驻麦克风状态胶囊与焦点抢占状态机；T15 字幕文本纠错、说话人重命名/改色/两人合并管理；T16 Galgame 遥测帧裁剪与金句持久化；T17 识别语种/热词、情绪事件标签、转录历史持久化与剧本导出；T18 矢量气泡雷达启动图标与五密度 PNG。
- **B（4 项完成，1 项跳过）**：T03 LAN 可达地址探测 + NSC 别名 DNS（`LanEndpoints`/`LanPolicyDns`/`network_security_config.xml`）；T04 WebSocket 读截止、ping/pong 心跳与确定性清理；T25 守护字幕注入 `POST /api/v1/captions` 与 WS `caption.push`；T26 用户级 LaunchAgent plist 与安装脚本。
- **C（2 项）**：T24 端侧语种/热词/情绪事件接口（`AsrLanguage`、`AsrRecognitionSettings`、`SenseVoiceTags`、`OnDeviceSpeechEngine` 扩展）；T23 应用内模型下载/校验/断点/解压与自包含 `ModelSetupScreen`（纯 Kotlin bzip2/tar，25 个 models 包测试）。
- **D（3 项）**：T07 中英双语隐私政策草案与 PICO 商店字段草稿；T08 旧深色视觉归档、商店素材清单与校验器；T28 文档命令漂移修复与 LaunchAgent/麦克风守护 runbook。
- **E（5 项完成，6 项跳过）**：T05 发布签名配置（环境变量/可选 `keystore.properties`）、版本对齐 0.2.0/2 与签名校验脚本；T06 真机验收清单 + 只读证据采样器 + 提交内 fake-adb 自测；T29 PR 模板与 PR #1 50 线程分类路由；T30 签名发布重建 runbook；CI 扩展（签名 release job、零泄漏/脚本/文档卫生审计 job）。跳过项均为需要用户本人授权或真机/外部账户的动作（GitHub 写操作、真实签名、真机验收）。

### 1.3 集成分支补齐的契约接缝 / Contract seams closed on the integration branch

每个契约一个 `contract:` 提交：

| 契约 / Contract | 提交 / Commit | 集成补齐内容 / Gap closed |
| --- | --- | --- |
| [E-T05](contracts/E-T05.md) | `90ed012` | 根 `.gitignore` 增加 `android/keystore.properties`、`*.jks`、`*.keystore`，防止发布密钥入库 / ignore release signing secrets |
| [C-T24](contracts/C-T24.md) / [A-T17](contracts/A-T17.md) | `ff6d150` | Android `HoloVoiceProtocol.parseSegment` 读取 `events` 数组/单值 `event` 并归一化原始 SenseVoice 标签；Go `hub.CaptionSegment.Events` + `hub.NormalizeEventIDs`，server 字幕映射、HTTP 注入与 WS `caption.push` 全链路透传；Python worker `RecognitionResult.events` 从 `res.event` 与内嵌标签归一化输出。新增 Go/Android/Python 测试 / events end-to-end passthrough |
| [A-T18](contracts/A-T18.md) | `45096f7` | CI 像素校验扩展到 48/72/96/144/512/1024 六个密度图标（精确尺寸、8-bit、四角透明）；裁定保留 xxxhdpi 1024 PXRC/商店主图并接受 `IconDipSize` 警告（运行时走 anydpi-v26 矢量）/ CI density checks + xxxhdpi decision |
| [A-T13](contracts/A-T13.md) | `e2685ec` | `requestPairingCode`（`POST /api/v1/pair/start`）改用 `wireUrl(...)` 别名改写，补上 T13 QR 局域网明文路径最后一个原始私网 IP 调用；新增拦截器录制测试 / pair/start LAN alias fix |
| [A-T15](contracts/A-T15.md) | `91358c3` | `HoloVoiceDaemonClient` 新增 `sendSpeakerMerge`（WS `speaker.merge`）与 `postSpeakerMerge`（HTTP merge 兜底）；`HoloVoiceController.mergeSpeakers` 在本地 reducer/持久化后传播合并，MAC_LAN 档位走 HTTP 兜底；新增控制器接线测试与客户端路由/体测试 / speaker merge daemon propagation |
| [A-T10](contracts/A-T10.md) | `51df12f` | 分组设置隐私摘要顶部新增「查看完整隐私政策」按钮；`HoloVoiceOsHooks` 增加 `PRIVACY_POLICY_URL`（指向公开仓库 `docs/PRIVACY.md`）与 `openPrivacyPolicy`（ACTION_VIEW，失败兜底）；中英字符串与目录测试 / full privacy policy entry |
| [A-T09](contracts/A-T09.md) / [C-T23](contracts/C-T23.md) | `2e1d31d` | 首启 Ready 步模型缺失卡新增「在头显内下载模型」主按钮；分组设置「音源/后端」组新增「离线模型」行（按 `modelStatus.ready` 显示状态）；`HoloVoiceMainWindow` 以顶层覆盖层挂载 C 区自包含 `ModelSetupScreen`，关闭后调用 `refreshOnDeviceModels()` 重新发现/初始化；中英字符串与目录测试 / ModelSetupScreen navigation wiring |
| [E-T29](contracts/E-T29.md) | `b771b11` | 裁定 `android/.../translate/` 包归属 A 区 Android 客户端层；收口 U03：把模型 id 匹配抽为对称、大小写不敏感、隐式 `:latest` 的纯函数 `ClausePrefixTranslator.modelIdMatches` 并补 Ollama `llama3:latest` 用例；在 `release/PR1_REVIEW_TRIAGE.md` 追加集成裁定与合流状态 / translate ownership ruling + U03 matcher hardening |

另有一个工程卫生提交 `8dce07d`（忽略 worktree 复用主检出 `node_modules` 的符号链接，避免误提交绝对路径链接）。

The contracts that were already fully delivered inside their zones (B-T03 transport, B-T25 injection API, C-T23 screen itself, A-T18 icon assets/tests, E-T05 Gradle signing, E-T29 triage draft) needed no new code; the table above lists only the cross-zone seams that the contracts explicitly assigned to integration or that were left as the one missing sender/parser/navigation/CI/ignore/ruling.

### 1.4 截图 / Screenshots

使用仓库自带的 `web/scripts/capture-demo.mjs`（Playwright 无头 Chromium，1440x860 @2x，无后端会话、无麦克风、无登录、无账号数据）对合并后的 Web 生产构建截图 4 张，放入 [`shots/`](shots/README.md)：

Four headless fixture renders of the merged Web production build (no daemon session, no mic, no login, no account data) were captured with the repo's own Playwright script into [`shots/`](shots/README.md):

1. [`shots/01-spatial-mr-stage.png`](shots/01-spatial-mr-stage.png) — 空间 MR 舞台引擎就绪等待态（浅色 Cloud Crystal 主题）/ Spatial MR stage ready state.
2. [`shots/02-galgame-vn-mode.png`](shots/02-galgame-vn-mode.png) — Galgame 模式锚定名牌卡 + 打字机对话框 + 金句/历史入口 / Galgame anchored nameplate and typewriter box.
3. [`shots/03-feishu-transcript-drawer.png`](shots/03-feishu-transcript-drawer.png) — 沉静转录抽屉、说话人过滤、空态与 SRT/VTT/Markdown 导出 / Calm transcript drawer with filters and export.
4. [`shots/04-provider-voiceprint-modal.png`](shots/04-provider-voiceprint-modal.png) — 语音引擎与声纹设置（本地 sherpa-onnx、云服务商、loopback 地址、语种）/ Provider & voiceprint settings.

脚本内置无 `autofocus`、控件命中区 ≥60px、无控制台/页面错误门禁，本次全部通过（8 个控件、最小命中 60px）。

### 1.5 文档与治理 / Docs and governance

- 本说明：[`docs/iterate/PR_DESCRIPTION.zh-en.md`](PR_DESCRIPTION.zh-en.md)（本文件）。
- 契约原文保留在 [`contracts/`](contracts/)（A-T09/A-T10/A-T13/A-T15/A-T17/A-T18、B-T03/B-T25、C-T23/C-T24、E-T05/E-T29）。
- E 区交付的真机验收清单 [`../../release/DEVICE_ACCEPTANCE_CHECKLIST.md`](../../release/DEVICE_ACCEPTANCE_CHECKLIST.md)、PR 线程分类 [`../../release/PR1_REVIEW_TRIAGE.md`](../../release/PR1_REVIEW_TRIAGE.md)（已追加集成裁定）、签名/发布 runbook 与商店素材校验器均随合并进入分支。
- 隐私政策草案 [`../PRIVACY.md`](../PRIVACY.md) 与托管步骤 [`../../store/PRIVACY_HOSTING.md`](../../store/PRIVACY_HOSTING.md) 随 D 区合入。

---

## 2. 对应的用户诉求 / User needs addressed

本轮直接服务于 HoloVoice XR 参加 PICO Space Program / Vibe Lab 2026 与日常佩戴使用的一组真实诉求：

This round answers the real needs behind the HoloVoice XR PICO Space Program / Vibe Lab 2026 iteration and daily headset use:

1. **开箱即用、权限不卡死**：首启三步引导（麦克风→可选相机→就绪）与拒绝后的恢复卡/系统设置 shortcut；模型缺失时可直接在头显内下载校验五个离线构件，也保留 adb 脚本与其他音源兜底。/ First-run guidance with permission-recovery and in-headset model supply.
2. **长会议稳定、可管理**：WS 心跳/读截止与确定性清理；常驻麦克风状态胶囊与焦点抢占；手机伴侣连接韧性；字幕历史杀进程可恢复；SRT/VTT/Markdown/剧本导出与系统分享。/ Long-session stability, mic coexistence, history persistence and export.
3. **字幕准、分得清人、看得清**：多说话人面部锚定多卡、Galgame 演出；文本纠错、说话人重命名/颜色/两人合并；情绪与笑声/掌声/音乐事件标签；6 语种强制与热词偏置；浅色/高对比/字号/色盲等无障碍设置。/ Accurate, attributable, accessible captions with editing and speaker management.
4. **局域网配对可信可用**：QR 使用真实可达 LAN 基址与 NSC 别名策略，同网/可达状态可见，六位码主路径保留；配对与字幕走标准鉴权。/ Trustworthy LAN pairing under the strict Android network security config.
5. **跨端/Agent 可注入字幕**：守护提供带 Bearer 鉴权的字幕注入 HTTP/WS 接口与标准扇出，供套件 `captions push`（分区 F）与自有 CLI 复用。/ Standard caption injection API for tooling and agents.
6. **可发布、可验收、可审计**：签名配置与 CI 签名 job、版本统一、零泄漏审计、商店双语素材与隐私政策草案、真机验收清单与 fake-adb 自测、LaunchAgent 与发布 runbook。/ Release engineering, store compliance drafts and device acceptance evidence.

---

## 3. 测试结果 / Test results

所有命令均在集成 worktree 内执行；Gradle 按本机规则加 `--offline --max-workers=2`，使用 Temurin 21 与本机 Android SDK；缺失的 `web/node_modules` 与 sherpa AAR 按分区 A 既有先例从主检出目录符号链接（均被 gitignore，不入库）。

All commands ran inside the integration worktree; Gradle used `--offline --max-workers=2` with Temurin 21 and the local Android SDK. The gitignored `web/node_modules` and sherpa AAR were symlinked from the main checkout following zone A's own precedent; neither is committed.

| 套件 / Suite | 命令 / Command | 结果 / Result |
| --- | --- | --- |
| Go 守护 / engine | `cd engine && go vet ./... && go test -race -count=1 ./...` | **PASS**：`vet` 0 问题；8 个包（api、auth、diarize、discovery、hub、providers、store、translate）`ok`，0 FAIL；含新增 `TestNormalizeEventIDs*`、`TestCaptionEventsPassthroughHTTPAndWS` / all packages green with `-race` |
| Python ASR worker | `cd engine/local_asr && python3 -B -m py_compile ... && python3 -B -m unittest discover -s tests` | **PASS**：11 例全 OK（原 7 + 新增事件归一化 4）/ 11 tests OK |
| Web 客户端 | `cd web && npm run typecheck && npm test && npm run build` | **PASS**：typecheck 0 错误；Vitest 4 文件 **24/24** 通过；生产构建成功（135 模块）/ typecheck, 24 Vitest tests and build green |
| Android 头显应用 | `cd android && ./gradlew testDebugUnitTest lintDebug --offline --max-workers=2 --no-daemon` | **PASS**：`testDebugUnitTest` 32 个测试类 **193 例 0 失败/0 错误/0 跳过**（含新增 `HoloVoiceDaemonClientWireTest` 3、`SpeakerMergePropagationTest` 2、协议事件 1、设置契约 2、U03 匹配 1，以及 A–E 全部既有测试）；`lintDebug` **0 Error**（48 warnings / 1 hint，含已裁定接受的 `IconDipSize`）/ 193 JVM tests and lint 0 errors |
| 商店素材校验 | `cd store && python3 -B -m unittest test_validate_store -v` + `validate_store.py --root <repo>` | **PASS**：20 例全 OK；清单双语键、隐私覆盖、素材尺寸/数量校验通过 / 20 validator tests + validator OK |
| 发布脚本自测 | `make test-release-scripts`（fake-adb 采样器） | **PASS**：3 个场景 11 条断言全过 / 3 scenarios pass |
| 零泄漏审计 | `make audit` | **PASS**：无硬件序列号、CGNAT/RFC1918 字面量、令牌、私钥、内部主机名 / zero-leak audit passed |
| CI 工作流校验 | Ruby YAML 解析 `ci.yml`；抽取内嵌 Python `py_compile`；本地运行 T18 密度校验块 | **PASS**：YAML 合法、内嵌 Python 语法通过、六个密度 PNG 尺寸/位深/角透明断言全部通过 / workflow YAML and embedded checks validated |
| 截图渲染 | `node web/scripts/capture-demo.mjs --out-dir docs/iterate/shots` | **PASS**：4 张截图；ergonomics 与 console/page error 门禁通过 / 4 shots with gates green |

合并后、契约改动前的基线全量 Android 运行也曾全绿（30 类 184 例），证明五次合流本身没有引入编译/测试回归；契约新增测试后最终为 32 类 193 例。

The pre-contract merged baseline already passed the full Android suite (30 classes / 184 tests), showing the merges themselves caused no regression; the final contract-augmented run is 32 classes / 193 tests.

---

## 4. 截图清单 / Screenshot inventory

| 文件 / File | 内容 / Content | 数据来源 / Data |
| --- | --- | --- |
| [`shots/01-spatial-mr-stage.png`](shots/01-spatial-mr-stage.png) | 空间 MR 舞台就绪态 / Spatial MR ready stage | 无头浏览器夹具渲染，空态 / headless fixture, empty state |
| [`shots/02-galgame-vn-mode.png`](shots/02-galgame-vn-mode.png) | Galgame 演出模式 / Galgame VN mode | 同上 / same |
| [`shots/03-feishu-transcript-drawer.png`](shots/03-feishu-transcript-drawer.png) | 转录抽屉与导出 / Transcript drawer & export | 同上 / same |
| [`shots/04-provider-voiceprint-modal.png`](shots/04-provider-voiceprint-modal.png) | 引擎/声纹设置 / Provider & voiceprint settings | 同上；仅 loopback 默认地址与空令牌占位 / loopback default only, empty token |

截图说明与复现命令见 [`shots/README.md`](shots/README.md)。截图只包含测试夹具渲染的界面，不含任何真实账号、飞书/Lark 内容、配对码、令牌或设备序列号。

Provenance and reproduction steps are in [`shots/README.md`](shots/README.md). The images contain only fixture-rendered UI: no real account, no Lark/Feishu content, no pairing code, token or device serial.

---

## 5. 已知限制与真机/真服务待验项 / Known limitations and device-pending items

本轮集成环境没有 PICO 设备/模拟器、不运行 adb、不安装 APK、不做外部写操作，因此以下项目只完成了 JVM/Go/Python 级验证，明确标注待真机或本人执行：

This integration environment has no PICO device/emulator, does not run adb or install APKs, and performs no external writes. The following are verified only at JVM/Go/Python level and are explicitly pending real-device or operator action:

1. **Android Compose 界面与导航**：首启三步骤、拒绝恢复卡、分组设置六组、`ModelSetupScreen` 全屏承载与关闭后重检、说话人管理两步合并、字幕编辑/事件标签、Mic 胶囊、新启动图标在 PICO OS 6 空间 Compose 下的布局/焦点/遮罩/安全区。JVM 状态机与目录测试覆盖逻辑，但 Compose 渲染无 Robolectric/UI 测试基础设施；Android 截图需 T06 真机窗口采集。/ Compose layout, focus navigation and icon masking on PICO OS 6.
2. **T06 真机验收**：按 [`../../release/DEVICE_ACCEPTANCE_CHECKLIST.md`](../../release/DEVICE_ACCEPTANCE_CHECKLIST.md) 执行只读证据采样；fake-adb 自测已在仓内通过，但真实 adb/设备未运行。/ Real-device acceptance sampler run.
3. **LAN/NSC 端到端**：别名 DNS（`LanPolicyDns`）在不同 PICO OS/Android 版本的行为、真实 Wi-Fi 下 mDNS 选地址、QR 扫码与手机配对、明文 LAN `/companion` 页手机麦克风安全上下文限制（需后续 TLS 契约）。/ NSC alias DNS and phone pairing on real Wi-Fi.
4. **T23 应用内模型下载**：五个构件的真实网络下载、SHA-256 校验、断点续传、bzip2/tar 解压与安装后 `OfflineModelRegistry` 发现；纯 Kotlin 解压已用真实归档做过字节级验证（C 区证据），但头显内下载流程待真机。离线翻译 1.1GB 模型 + llama.cpp 运行时仍走 `scripts/push-offline-models.sh` 高级 adb 路径。/ In-app model download on device; offline MT script remains adb-only.
5. **T24 真实识别质量**：强制 ja/ko/yue 与热词偏置准确率、笑声/掌声/音乐事件标签准确率、Python worker 真实 SenseVoice `res.event` 输出与 Go 透传的端到端链路（本轮无模型缓存运行）。/ Real ASR accuracy and event-tag quality.
6. **U03 翻译探针**：`modelIdMatches` 已有单测，但对真实 Ollama/llama.cpp `/v1/models` 的探针行为待本地服务或真机验证。/ Real Ollama probe.
7. **隐私政策托管**：[`../PRIVACY.md`](../PRIVACY.md) 仍是含运营主体/邮箱/托管 URL 占位符的草案；应用内入口当前指向公开仓库 `main` 上的 `docs/PRIVACY.md`（合并/推送后可访问）。运营者定稿并托管（GitHub Pages/自有域名）后，需把 `HoloVoiceOsHooks.PRIVACY_POLICY_URL` 与 `store/listing.*.md` 的 `privacy_url` 替换为最终 URL（步骤见 [`../../store/PRIVACY_HOSTING.md`](../../store/PRIVACY_HOSTING.md)）。/ Privacy policy finalization and hosted URL backfill.
8. **发布签名**：本机无真实 keystore 与 GitHub Secrets；E 区用一次性测试 keystore 验证过 `assembleRelease` 签名/对齐/版本读回，CI 签名 job 由 secrets 门控，缺凭据时 Gradle 回退 unsigned release。真实签名与 T30 重建 runbook 由本人执行。/ Real signing and secrets.
9. **PR #1 评审线程**：37 条未解决机器人线程的回复/resolve/PR 正文编辑/合并均为外部写操作，本轮未执行；集成裁定与逐条路由见 [`../../release/PR1_REVIEW_TRIAGE.md`](../../release/PR1_REVIEW_TRIAGE.md)。授权后按该文件第 66–71 行批量收口，并引用本分支契约提交 SHA。/ GitHub thread closure requires user authorization.
10. **分区 F（Web/工具链）**：U11（P1 浅色 partial 对比）、U13/U14/U19/U25/U27 等 6 条 Web 线程与 `spacepro captions push`（T31/T33）在套件仓库处理；本分支的 4 张 Web 截图是合并基点的 Web 客户端，不含 F 区后续修复。/ Zone F web/toolkit work is out of scope here.
11. **分支未推送**：按任务规则未 `git push`、未加远程、未建标签；本说明可直接作为用户推送后开 PR 的正文基础。/ Branch is local-only.

---

## 6. 风险与回滚 / Risks and rollback

- **合并风险低**：五次合并零冲突且重叠内容字节一致；合并后基线全量测试已绿。回滚方式：集成分支可直接 reset 到合并前基点 `583c0a2`，或按合并提交 `3c52122/44fbb31/5ef21e2/4968871/3bea475` 逐个 `git revert -m 1`。/ Low merge risk; revertible per merge commit.
- **跨区接线未经设备端到端**：新增的事件透传、merge 传播、ModelSetup 导航、隐私 Intent 均有单元/线协议测试，但 Compose 与 OkHttp/NSC 在真机的组合行为未验证；若真机出现问题，各契约提交独立可 revert（`ff6d150`/`91358c3`/`2e1d31d`/`51df12f`/`e2685ec`/`45096f7`/`90ed012`/E-T29 提交）。/ Contract commits are independently revertible.
- **CI 环境差异**：GitHub CI 会执行 `npm ci`、Gradle 联网拉取 sherpa AAR（有 cache 与 fetch 步骤）、完整 APK 构建与扩展后的像素校验；本地已离线跑通 JVM/lint 并独立验证 CI 内嵌 Python，但未在 Ubuntu runner 上跑整条 workflow。/ CI runner differences remain.
- **本地符号链接不入库**：`web/node_modules` 与 `android/app/libs/*.aar` 是本机复用的符号链接/忽略二进制；CI 有独立的 AAR 缓存/下载与 `git ls-files` 大二进制守卫，不会依赖这些链接。/ Local symlinks are gitignored; CI fetches its own deps.
- **隐私 URL 为临时权威指向**：在政策定稿托管前，应用「查看完整隐私政策」打开的是仓库文档页；若该路径在 PR 合并前不可公开访问，审核演示时应先完成托管或临时替换常量。/ Privacy URL is a interim canonical pointer.
- **测试计数以本机 JVM/Go/Python/Node 为准**：未运行真机 instrumentation 与设备截图；CI 的 Android job 会在 Ubuntu 上重跑同一套 `testDebugUnitTest`/`lintDebug`/assemble。/ Counts are local; CI re-runs them.

---

## 7. 建议的后续动作 / Suggested next steps

1. 用户本人在 PICO Space Pro 上按 T06 清单完成真机验收并采集截图/证据（重点：首启+ModelSetup、分组设置新行、说话人管理、QR 配对、启动图标回读）。
2. 定稿并托管中英隐私政策，回填 `HoloVoiceOsHooks.PRIVACY_POLICY_URL` 与商店 `privacy_url`。
3. 配置 GitHub Secrets 后由标签/手动触发签名 release job，按 T30 runbook 重建并校验。
4. 授权后按 `release/PR1_REVIEW_TRIAGE.md` 批量回复/resolve PR #1 线程，引用本分支契约 SHA；F 区线程转套件仓库。
5. 用户确认后推送 `claude/hv-xr-iterate` 并以本文件为基础创建中英双语 PR；CI 全绿后由用户决定合并。
