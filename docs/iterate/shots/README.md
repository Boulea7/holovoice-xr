# Iteration screenshots / 迭代界面截图

These images are headless renders of the **WebSpatial React client** produced by the
repository's own fixture capture script, with no daemon session, no microphone, no
login and no account data. They show the empty/ready states of the shipped UI.

这些图片是仓库自带的夹具截图脚本在无头 Chromium 中对 **WebSpatial React 客户端**
生产构建的渲染结果：没有守护进程会话、没有麦克风、没有登录、没有任何账号数据，
画面均为已就绪/空态界面。

## Reproduce / 复现

```bash
cd web
npm ci            # or symlink node_modules from a matching checkout
npm run build
node scripts/capture-demo.mjs --out-dir ../docs/iterate/shots --port 4181
```

The script (`web/scripts/capture-demo.mjs`) launches `vite preview`, drives the four
mode/modal transitions with Playwright, enforces the no-`autofocus` and >= 60 px
hit-target ergonomics gates, and fails on any console/page error. The capture used
Playwright Chromium 1255 at 1440x860 CSS viewport with deviceScaleFactor 2
(2880x1720 PNGs), on 2026-12-04.

截图脚本 `web/scripts/capture-demo.mjs` 启动 `vite preview`，用 Playwright 依次切换
四个模式/弹层，并校验无 `autofocus`、控件命中区 ≥ 60 px、无控制台/页面错误。
本次使用 Playwright Chromium 1255、1440x860 CSS 视口、deviceScaleFactor 2
（输出 2880x1720 PNG），日期 2026-12-04。

## Contents / 清单

| File | Screen |
| --- | --- |
| `01-spatial-mr-stage.png` | Spatial MR stage, engine-ready waiting state (light Cloud Crystal theme) / 空间 MR 舞台，引擎就绪等待态（浅色主题） |
| `02-galgame-vn-mode.png` | Galgame novel mode: anchored nameplate card, typewriter dialogue box, pinned-quote/history entries / Galgame 演出模式：锚定名牌卡、打字机对话框、金句/历史入口 |
| `03-feishu-transcript-drawer.png` | Calm transcript drawer with speaker filters, empty transcript and SRT/VTT/Markdown export / 沉静转录抽屉：说话人过滤、空转录、SRT/VTT/Markdown 导出 |
| `04-provider-voiceprint-modal.png` | Speech provider & voiceprint settings: local sherpa-onnx, cloud providers, loopback daemon address, language chips / 语音引擎与声纹设置：本地 sherpa-onnx、云服务商、loopback 守护地址、语种选择 |

## Not covered here / 未覆盖

The Android Compose headset screens added/changed by zones A–E and the integration
contracts (first-launch guide with the in-app ModelSetup entry, grouped settings with
the offline-models row and full-privacy-policy entry, speaker management sheet,
caption editing/event chips, redrawn launcher icon, ModelSetupScreen download flow)
are verified by JVM unit tests and lint on the integration branch but **not**
screenshotted here: producing them requires the PICO OS 6 emulator/device or a
device render pipeline that this integration run does not have. Those captures are
tracked as 真机/模拟器待验 under `release/DEVICE_ACCEPTANCE_CHECKLIST.md` (T06/T18/T23).

A–E 分区与集成契约新增/改动的 Android Compose 头显界面（含应用内模型下载入口的
首启引导、带离线模型行与完整隐私政策入口的分组设置、说话人管理面板、字幕编辑与
事件标签、重绘启动图标、ModelSetupScreen 下载流程）已由集成分支的 JVM 单测与 lint
覆盖，但本轮没有截图：它们需要 PICO OS 6 模拟器/真机或设备渲染管线。相关截图按
`release/DEVICE_ACCEPTANCE_CHECKLIST.md`（T06/T18/T23）列为真机/模拟器待验。
