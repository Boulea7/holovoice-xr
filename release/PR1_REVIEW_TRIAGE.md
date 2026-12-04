# PR #1 自动评审线程分类快照（T29 准备稿）

- 快照时间：2026-12-04（第一轮分区 E 工作期间，只读拉取）。
- 数据源：`gh api graphql` 只读查询 `Boulea7/holovoice-xr` PR #1（`feat/headset-caption-controls` → `main`，状态 OPEN）。
- GitHub 上 PR 头：`4b3400c`；各分区 worktree 的集成基点为本地 `583c0a2`（比 PR 头多一个本机提交 `583c0a2`，2026-12-04 13:31 +08:00）。
- 线程总数 50；**未解决 37**，全部来自自动评审机器人：`cubic-dev-ai` 33 条、`chatgpt-codex-connector` 4 条；无未解决的人工评审线程。其中 8 条已 outdated（评论所指代码行在后续提交中变动）。
- 优先级分布（机器人自标）：P1 ×2（U02、U11），P2 ×23，P3 ×12。
- 分区 E 本轮**未回复任何线程、未 resolve、未改 PR 正文**：PR 线程/评论状态属外部写操作，按待办第四节第 6 条需用户本人明确授权。本文件是分类与处置草稿，供用户授权后批量执行，或回流各分区下一轮修复。
- 链接格式 `discussion_r<comment-id>` 可直接打开对应评论。

## 按分区路由汇总

| 分区 | 条数 | 线程编号 | 对应待办任务 |
|---|---|---|---|
| A（头显应用） | 21 | U01,U04,U05,U06,U07,U08,U09,U10,U12,U20,U21,U23,U28,U30,U31,U32,U33,U34,U35,U36,U37 | T02(U28)、T09(U06,U09)、T10(U12,U23,U32)、T11/T12(U05,U31)、T13(U07)、T14(U08,U20,U21)、T17(U33)、导出/状态机收尾(U30,U34,U35,U36,U37,U01,U10,U04) |
| B（服务端/协议/companion） | 6 | U16,U17,U22,U24,U26,U29 | T03(U16)、companion 韧性与样式(U17,U22,U24,U29)、worker 探测(U26) |
| C（模型/ASR/脚本） | 2 | U02,U15 | U02 模型发布脚本（P1，真机验证 toybox）；U15 ASR 释放健壮性（T24 批次） |
| D（文档） | 1 | U18 | T28 文档校对，与 B 的 T03 明文策略联动 |
| F（Web） | 6 | U11,U13,U14,U19,U25,U27 | T32（U11 为 P1 浅色主题回归）、Web manifest 图标(U27)、文案(U19) |
| 归属待集成者裁定 | 1 | U03 | `android/.../translate/ClausePrefixTranslator.kt` 不在第三节任何分区的显式目录清单内，见 `docs/iterate/contracts/E-T29.md` |

## 逐条分类与建议处置

处置标记含义：**核对后回复 resolve** = 后续提交大概率已修复，需属主分区对照集成基点验证并在 PR 贴出 commit SHA；**修复** = 当前代码仍有问题，回流对应分区；**文案/测试** = 小修或测试改名/补强。

| ID | 评论 | 机器人/级别 | outdated | 位置 | 问题摘要 | 属主 | 建议处置 |
|---|---|---|---|---|---|---|---|
| U01 | [r4782494940](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782494940) | codex P2 | 是 | `android/.../state/HoloVoiceController.kt:1025` | 手机输入拥有会话时应启动 enrollment 麦克风 | A | 核对 `d986556`/`2788ac3`/`583c0a2` 手机会话与互斥修复路径及测试；已覆盖则回复 SHA 并 resolve |
| U02 | [r4782541428](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541428) | cubic P1 conf8 | 是 | `scripts/spacepro-offline-translator.py:160` | 发布到头显时 Android toybox `mv` 不支持 GNU `-T`，全新 setup 失败 | C | 当前 HEAD 第 178 行仍为 `toybox mv -Tn`；C 在 T06 真机或隔离设备上验证 PICO toybox 是否支持 `-T`，不支持则改兼容写法并加脚本测试；P1 优先 |
| U03 | [r4782541438](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541438) | cubic P2 conf5 | 是 | `android/.../translate/ClausePrefixTranslator.kt:204` | 精确 id 匹配把 `llama3:latest` 类 Ollama 可达服务器误判为离线 | 待定 | 核对当前 id 归一化（tag/大小写）；修复并加单测；归属见 E-T29 契约 |
| U04 | [r4782541451](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541451) | cubic P2 conf6 | 否 | `android/app/src/test/.../CaptionStateMachineTest.kt:116` | `sessionRequested`/`micStreaming` 断言在 provider-modal 流程中不可能失败，拒麦路径未真正覆盖 | A | 补强驱动式测试覆盖拒绝麦克风后的状态；并入 T09/T14 测试批次 |
| U05 | [r4782541509](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541509) | cubic P2 conf6 | 是 | `android/.../ui/HoloVoiceTheme.kt:131` | 变暗逻辑作用于全部说话人色，亮色（如 `#38BDF8`）被压暗 | A | 与 T11 配色/对比度、T12 收口合并：按亮度自适应或仅限旧调色板；加颜色映射单测 |
| U06 | [r4782541550](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541550) | cubic P2 conf6 | 否 | `android/.../platform/LaunchActivity.kt:53` | 移除启动提示后再无 `POST_NOTIFICATIONS` 请求，Android 13+ 前台服务通知缺失 | A | T09/T14：在前台服务启动前请求通知权限并处理拒绝；加状态/流程测试 |
| U07 | [r4782541563](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541563) | cubic P2 conf8 | 否 | `android/.../ui/VoiceprintAndProviderModals.kt:569` | 默认 loopback daemonUrl 使 companion 弹窗无可用连接目标 | A | 由 T13 解决：QR/基址改用 T03 局域网可达地址，加同网提示与可达状态；对接 B 的 T03 |
| U08 | [r4782541590](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541590) | cubic P3 conf6 | 是 | `android/.../ui/SpatialMrCaptionsView.kt:321` | 有字幕前的 gate 隐藏佩戴者 Dock 与 RMS 电平表，`spatial_self_waiting` 不可见 | A | T14 麦克风状态胶囊常驻（含聆听占位与电平）；核对当前 gate |
| U09 | [r4782541604](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4782541604) | cubic P3 conf5 | 是 | `android/.../platform/LaunchActivity.kt:158` | 旧版本已拒权限无 `permission_prompts` 标记，首次点击静默失败 | A | T09 拒绝恢复卡 + 旧状态兜底；与 U06 同批 |
| U10 | [r4783739323](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783739323) | codex P2 | 否 | `android/.../state/HoloVoiceController.kt:662` | 可选 daemon 断开时保留独立手机输入 | A | `583c0a2` 与 `d986556` 正对该场景；A 核对逻辑与 companion 测试后回复 SHA/补测 |
| U11 | [r4783785812](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785812) | cubic **P1** conf8 | 否 | `web/src/styles/tokens.css:25` | 浅色玻璃切换后 `.hv-caption-text.partial` 仍用深色主题浅色字，直播部分字幕对比失效 | F | T32 首批修复：partial 颜色令牌化，补样式/截图证据；P1 |
| U12 | [r4783785829](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785829) | cubic P2 conf5 | 否 | `android/.../ui/HoloVoiceMainWindow.kt:264` | companion-tier 开关不再关闭 QR modal（丢失 `closeCompanionModal` 回调） | A | T10/T13 改造时恢复关闭行为并加状态测试 |
| U13 | [r4783785856](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785856) | cubic P2 conf5 | 否 | `web/src/styles/app.css:1447` | 窄视口展开 rail 224px，stage 只预留 68px | F | T32 响应式布局收紧，390px 截图复核 |
| U14 | [r4783785868](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785868) | cubic P2 conf7 | 否 | `web/src/styles/app.css:533` | 活跃说话人高亮阴影与休息卡相同，speaking 高亮消失 | F | T32 恢复 `.hv-speaker-anchor.speaking` 高亮，与 A 的 T01/T02 色体系对齐 |
| U15 | [r4783785881](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785881) | cubic P2 conf5 | 否 | `android/.../asr/OnDeviceSpeechEngine.kt:294` | `clearEnrollment()` 释放 enrollment VAD 未包 `runCatching`，native 释放抛错会中断 release | C | 与 `releaseInternal` 其他释放一致加保护并补测试；可并入 T24 |
| U16 | [r4783785886](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785886) | cubic P2 conf5 | 否 | `android/.../network/HoloVoiceDaemonClient.kt:281` | `asHttpUrl` 拒绝无 scheme 地址而 `toHttpUrl`/`toWebSocketUrl` 接受，origin 校验不一致 | B | T03「客户端基址解析修正」范围：统一归一化与校验，补 network 单测 |
| U17 | [r4783785923](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785923) | cubic P2 conf10 | 是 | `engine/internal/api/companion_page.go:445` | 无效 `?code` 使页面停在 `connecting`，不开 WS 也无恢复控件 | B | `d986556` 大改 companion 页与配对测试；B 核对错误码路径与恢复 UI，已修则回复 resolve |
| U18 | [r4783785942](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785942) | cubic P2 conf8 | 否 | `README.md:213` | 文档推荐明文 LAN HTTP，但 companion 以 `ws://` query 携带 bearer token 且音频/字幕明文 | D | T28 与 B 的 T03 安全方案联动：策略定稿后修正 README 表述与风险边界；README 归 D |
| U19 | [r4783785962](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785962) | cubic P2 conf9 | 否 | `web/src/i18n.ts:150` | 界面内设置命令只启动 Go daemon，漏了本地 ASR worker（`:9489`），照做不可用 | F/D | F 修 web 文案；D 在 T28 的 SKILL/README 补 worker 启动；集成者协调两处 |
| U20 | [r4783785971](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785971) | cubic P3 conf7 | 否 | `android/app/src/test/.../HeadsetMicrophoneTest.kt:23` | 测试名声称 enrollment 共享采集，实际断言 acquire 返回 null（互斥拒绝） | A | 测试重命名使语义与互斥边界一致；T14 批次 |
| U21 | [r4783785982](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785982) | cubic P3 conf7 | 否 | `android/app/src/test/.../HeadsetMicrophoneTest.kt:13` | 测试名说 `phoneInput` 但用例未触及手机输入 | A | 重命名或补手机输入路径用例 |
| U22 | [r4783785997](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783785997) | cubic P3 conf5 | 否 | `engine/internal/api/companion_page.go:66` | 配对按钮 disabled 期间仍为深色，看起来可点 | B | 样式小修：active 背景限定 `:not(:disabled)`；与 U24/U29 同批 |
| U23 | [r4783786015](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783786015) | cubic P3 conf9 | 否 | `android/.../ui/SpatialMrCaptionsView.kt:194` | 横向滚动 Row 中 weighted spacer 被 Compose 忽略，径向预设布局错位 | A | T10 换行/溢出菜单改造与 T02 径向布局时修复 |
| U24 | [r4783786028](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783786028) | cubic P3 conf8 | 否 | `engine/internal/api/companion_page.go:29` | `viewport-fit=cover` 但未预留安全区 inset | B | 加 `env(safe-area-inset-top/left/right)` padding；390px 截图复核 |
| U25 | [r4783786034](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783786034) | cubic P3 conf10 | 否 | `web/src/styles/app.css:1431` | 高对比规则选择器 `.hv-input` 不存在，漏过真实输入框 | F | T32 改选择器为 `.hv-search-input, .hv-rename-input` 并加高对比证据 |
| U26 | [r4783904787](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4783904787) | cubic P2 conf5 | 否 | `engine/internal/providers/local.go:67` | `LOCAL_ASR_URL` 给 WS 端点而无 HTTP URL 时，健康探测打到 WS 端口 9490 | B | 探测前归一化/推导 HTTP 基址或显式校验；补 Go 单测 |
| U27 | [r4787999071](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4787999071) | cubic P3 conf8 | 否 | `web/public/app.webmanifest:5` | manifest 无栅格图标回退，不支持 SVG 图标的浏览器安装后无可用图标 | F | 补 PNG 图标条目与资源；T32 批次 |
| U28 | [r4788016144](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4788016144) | codex P2 | 否 | `android/.../ui/SpatialMrCaptionsView.kt:289` | 限制字幕卡数量后当前说话人可能被淘汰 | A | 直接对应 T02：淘汰策略必须保留当前活跃说话人；补映射/淘汰单测 |
| U29 | [r4789710703](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4789710703) | cubic P3 conf6 | 否 | `engine/internal/api/companion_page.go:248` | `restoring` 仅在新配对时清除，「连接已恢复」提示常驻 | B | 成功连接后清除状态；补 companion 测试 |
| U30 | [r4790166906](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790166906) | codex P2 | 是 | `android/.../state/HoloVoiceController.kt:862` | 重置前必须定稿端侧未决 utterance | A | `4b3400c` 已引入 stopDrain/`finishSession` 定稿等待并新增 `CaptionStateMachineTest` 用例；A 核对后贴 SHA 回复并 resolve |
| U31 | [r4790192386](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790192386) | cubic P2 conf6 | 否 | `android/.../ui/FeishuCalmTranscriptView.kt:373` | 导出状态文本无 live-region，读屏不播报 Saving/Saved | A | 加 Compose liveRegion semantics；并入 T11 无障碍批次与组件测试 |
| U32 | [r4790192410](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790192410) | cubic P3 conf5 | 否 | `android/.../ui/FeishuCalmTranscriptView.kt:375` | 「Choose save location」按钮未传 size/colors，与同视图按钮不一致 | A | T10/T12 按钮体系统一 |
| U33 | [r4790192428](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790192428) | cubic P3 conf8 | 否 | `android/.../export/TranscriptDocument.kt:64` | `restore` 忽略 `remember` 的 24 小时截止，选择器超时后仍可保存过期 transcript | A | T17 持久化/导出批次传递 cutoff 并补往返测试 |
| U34 | [r4790548627](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790548627) | cubic P2 conf6 | 否 | `android/.../ui/FeishuCalmTranscriptView.kt:365` | 「Finishing the last caption…」状态在首次导出从不显示（PREPARING 早于预览面板） | A | `4b3400c` 改过该视图导出时序；A 核对状态机时序，修复触发点并补测试 |
| U35 | [r4790548636](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790548636) | cubic P2 conf5 | 否 | `android/.../state/CaptionStateMachine.kt:676` | 每个 partial 调 `retainStoppedPartials` 会清空 `activePartialBySpeaker` | A | 对照 `4b3400c` 的状态机改动与新增测试核对；必要时补回归用例 |
| U36 | [r4790548644](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790548644) | cubic P2 conf6 | 否 | `android/.../state/CaptionStateMachine.kt:462` | final 分支只清匹配 utteranceId 的 partial，可能残留同说话人旧 live partial | A | 同 U35 批次核对/补测 |
| U37 | [r4790548660](https://github.com/Boulea7/holovoice-xr/pull/1#discussion_r4790548660) | cubic P2 conf7 | 否 | `android/.../state/HoloVoiceController.kt:874` | 先清 `stopDrain` 再失效 native worker，晚到 final 可能进入新会话 | A | 核对当前 drain 完成/等待时序（`closeSessionInputs` 与 1034–1041 等待）；补协程并发测试 |

## 建议的 T29 收口顺序（需用户授权后执行）

1. 集成者合流 A–F 第一轮分支后，各分区按上表核对本分区行：已修复的记录 commit SHA；未修复的并入对应任务（多数已能挂到 T02/T03/T09/T10/T11/T13/T14/T17/T24/T28/T32）。
2. 用户授权后，用 `gh` 对每条线程发结论回复（修复 SHA /  wontfix 理由 / 后续任务号），并 resolve 已结论线程。批量 resolve 可用 GraphQL `resolveReviewThread`（需线程 node id；用本快照同款 `reviewThreads(first:100)` 查询获取 `id`）。
3. 把 T06 真机验收小节与 T08 素材链接补进 PR 正文（模板已在 `.github/PULL_REQUEST_TEMPLATE.md`，含真机证据与评审线程清单）。
4. CI 全绿且线程清零或逐条有结论后，由用户本人决定人工评审与合并；E 不执行合并、不推送、不打 tag。

## 本轮 E 已交付的 T29 仓内产物

- `.github/PULL_REQUEST_TEMPLATE.md`：PR 模板与检查清单（分区/测试证据/真机验收/签名合规/线程收口）。
- 本文件：只读快照与分类路由。
- 未做的外部动作（回复/resolve/PR 正文编辑/合并）计入 skipped，等待本人授权。

## 集成阶段裁定与合流状态（claude/hv-xr-iterate，2026-12-04）

五个分区分支 `claude/hv-xr-A..E` 已按 A→B→C→D→E 顺序以 `--no-ff` 合入集成分支（合并提交主题 `merge zone A` … `merge zone E`）。A 与 B 各自携带的 T03 提交、A 与 C 各自携带的 T24 提交内容逐字节一致（cherry-pick），其余文件范围互不重叠，五次合并均无冲突；重复内容由三方合并自动收敛，未丢失任何分区提交。

### U03 目录归属裁定（E-T29 契约要求集成者裁定）

`android/app/src/main/kotlin/dev/holovoice/xr/translate/` 包（`ClausePrefixTranslator.kt` 等 Android 端翻译管线）**划归分区 A 的 Android 客户端范围**：它由 `state/HoloVoiceController` 持有并被 galgame 双语演出（T01）与转录视图消费，属于与 A 的双语呈现同层的客户端翻译接线；分区 C 拥有的是 `asr/` 端侧识别与 `models/` 模型供给，分区 B 拥有的是 `protocol/` 与 Go 守护/协议，均不包含该包。此后 U03 及该包的评审回流按 A 路由处理。

### U03 代码项的集成收口

U03 指出的模型 id 精确匹配会把 `llama3:latest` 类 Ollama 可达服务误判为离线。合流后核对：探针已有 `:latest` 兜底且 `OnDeviceAndTranslationTest` 覆盖 `speech-mt` ↔ `speech-mt:latest`，但匹配仍是单向、大小写敏感。集成阶段将匹配抽为纯函数 `ClausePrefixTranslator.modelIdMatches(configured, listedId)`：对两侧对称应用隐式 `:latest` 标签并做 trim/大小写不敏感比较，显式非 latest 标签（如 `llama3:8b`）仍严格匹配；探针改为调用该函数，并新增 `modelIdMatchesNormalizesOllamaTagsCaseAndWhitespaceForU03` 用例（含 `llama3`/`llama3:latest` 双向、大小写与空白、不匹配反例）。该修复随 `contract: E-T29 ...` 提交；真实 Ollama/llama.cpp 服务的探针行为列入真机/本地服务待验。

### 其余 36 条线程与外部写操作

- 本表路由到 A/B/C/D 的线程，其对应任务批次（T02/T03/T06/T09/T10/T11/T13/T14/T15/T17/T18/T23/T24/T25/T26/T28/T29/T30）已在 A–E 分支交付并合流；集成阶段另按 `docs/iterate/contracts/` 补齐了跨分区接缝（A-T13 pair/start 别名、A-T15 merge 发送、C-T24 events 全链路、A-T09/C-T23 ModelSetupScreen 接线、A-T10 隐私政策入口、A-T18 密度 CI 校验、E-T05 ignore 模式）。各线程在 PR 上的逐条回复、resolve 与 PR 正文编辑仍属外部写操作，本轮集成按规则**未执行任何 GitHub 写操作、未推送、未建标签**；用户授权后可按本文件第 66–71 行流程批量收口，并在回复中引用集成分支的契约提交 SHA。
- 路由到 F 的 6 条（U11/U13/U14/U19/U25/U27，含 P1 的 U11 浅色 partial 对比）属于跨端 Web 与工具链分区，按本轮任务边界在套件仓库处理，不在 HoloVoice 集成分支内修改 `web/`。

