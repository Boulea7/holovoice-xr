# HoloVoice XR 商店与 README 视觉素材清单 / Visual Asset Manifest (T08)

本清单定义 T08 要求的 **6 张 2560×1440 真实界面详情图** 与 **4 类截图** 的文件路径、尺寸、状态与拍摄要点。机器可读表由 [`validate_store.py`](./validate_store.py) 解析并校验尺寸/数量：

```bash
python3 store/validate_store.py            # 校验已 ready 的素材与清单结构
python3 store/validate_store.py --strict  # T06 拍摄完成后：要求全部素材就位且尺寸精确
python3 -m unittest store.test_validate_store -v
```

状态约定：`ready` = 文件已在仓库且尺寸与表一致；`pending` = 待 T06 真机窗口拍摄/制作（依赖 A 区 T01/T02 合流后的可拍版本）。**真机待验**：6 张详情图与 3 张 pending 类别截图本轮无法在无设备条件下产出，本提交交付清单、校验器、旧图归档与 README/比赛包引用改接；图片本身在 T06 真机窗口按本清单补齐。

## 机器校验表 / Machine-checkable table

| ID | 路径 path | 尺寸 size | 状态 status | 内容与拍摄要点 |
| --- | --- | --- | --- | --- |
| `detail-01-pairing` | `android/assets/store/detail-01-pairing-2560x1440.png` | 2560x1440 | pending | 配对流程：头显配对弹窗展示 T03 局域网可达基址生成的 QR、「手机需同一网络」提示与可达性状态；六位配对码保持主路径（T13 后界面）。QR 与码必须脱敏或使用一次性测试码 |
| `detail-02-multi-speaker` | `android/assets/store/detail-02-multi-speaker-anchors-2560x1440.png` | 2560x1440 | pending | 分人锚定：2–3 位真实说话人同时在场，每人胸前上方一张双语锚定卡（不同说话人色徽），含离 FoV 箭头或径向座次；T02 验收画面 |
| `detail-03-bilingual-galgame` | `android/assets/store/detail-03-bilingual-galgame-2560x1440.png` | 2560x1440 | pending | 双语 galgame：打字机逐字演出、说话人色名牌、中文原文+英文译文双行、历史 backlog；只保留说话人名+台词+译文（T16 后无遥测徽章） |
| `detail-04-export` | `android/assets/store/detail-04-export-2560x1440.png` | 2560x1440 | pending | 导出：Android 系统文档选择器保存 SRT/VTT/Markdown 的真实流程与保存成功回读；可含导出文件内容快照 |
| `detail-05-offline` | `android/assets/store/detail-05-offline-ready-2560x1440.png` | 2560x1440 | pending | 离线：飞行模式或断网状态下「离线端侧引擎就绪」、模型就位与真实字幕；不得使用演示参数或合成夹具句冒充 |
| `detail-06-settings` | `android/assets/store/detail-06-settings-2560x1440.png` | 2560x1440 | pending | 设置：T10 分组设置页（音源/后端、字幕与翻译、声纹、手机伴侣、窗口与全空间、权限与隐私），浅色与高对比各一张可选 |
| `cat-empty-state` | `docs/media/caption-controls-headset.png` | 2480x1520 | ready | 当前浅色 Cloud Crystal 起点屏（字幕/对话/会议纪要分段 + 开始字幕 CTA）；已入库，为当前 UI 空态截图，非真机佩戴实拍 |
| `cat-live-captions` | `docs/media/store/cat-live-captions.png` | 2560x1440 | pending | 直播字幕：默认「字幕」Tab 窗内卡片行、流式部分文本与光标、电平表 |
| `cat-galgame` | `docs/media/store/cat-galgame.png` | 2560x1440 | pending | 对话（galgame）视图演出态：打字机、色徽、双语行、收藏 |
| `cat-full-space` | `docs/media/store/cat-full-space.png` | 2560x1440 | pending | 全空间 MR Stage：人物锚定卡与空间环境同框 |
| `cat-phone-companion` | `docs/media/phone-companion-pairing.png` | 390x844 | ready | 手机伴侣浅色配对页（390px 视口，已隔离验收）；可作为商店手机端辅助图或 README 配图 |

## 规格 / Specifications

- 详情图：PNG，**恰好 2560×1440**（16:9），8-bit；商店要求 4–7 张不同内容详情图，本清单 6 张覆盖配对、分人锚定、双语演出、导出、离线、设置。
- 类别截图：原始采集图按设备/工具原生分辨率保存到 `docs/media/store/`；入 README 时可等比缩放，不拉伸。
- 图标：商店 1024×1024 主图标由 A 区 T18 重做并与包内三层 PICO 图标一致；本清单不重复定义。
- 所有图片必须是**当前浅色 UI**（Cloud Crystal 白玻璃 + 深色主钮 + 克制描边），不得再使用 `docs/media/archive/` 与 `android/assets/archive/` 中的旧深色图作为当前界面证据。
- 字幕内容必须来自 T06 真实多人对话，或在画面/提交说明中明确标注为演练数据；禁止用合成夹具句冒充真实体验（对应 X3/B4.5 与 T08 验收）。
- 脱敏：QR、六位配对码、局域网地址、设备序列号、通知内容、任何飞书/Lark 内容必须模糊或使用一次性测试数据；发布前跑 `make audit` 并人工复核。

## T06 拍摄与制作流程 / Capture workflow (real-device window)

1. 先确认头显安装的是含 T01/T02（及 T10/T13/T16 相关改动）的同版浅色包，并核对版本与签名（T06 开场项）。
2. 用 KIT 的空间截图命令采集（优先）：
   ```bash
   spacepro xr capture-shot --out docs/media/store/raw/detail-02-raw.png --spatial --replace
   # 或经 ADB 回退：
   adb -s <serial> exec-out screencap -p > docs/media/store/raw/cat-full-space-raw.png
   ```
   视频证据用 `spacepro xr capture-video`；多人真人对话与 30 分钟 soak 由 T06 验收清单组织。
3. 按机器表的内容要点逐槽拍摄；每个槽位保留原始图到 `docs/media/store/raw/`（raw 不要求尺寸）。
4. 脱敏后裁切/缩放为目标尺寸（macOS 示例；也可用任意图像工具）：
   ```bash
   sips -c 1440 2560 raw.png --out android/assets/store/detail-02-multi-speaker-anchors-2560x1440.png
   # 若源图比例不同，先居中裁切到 16:9 再缩放，避免拉伸
   ```
5. 把状态从 `pending` 改为 `ready`（文件就位且尺寸正确后），运行：
   ```bash
   python3 store/validate_store.py --strict
   make audit
   ```
6. 按下方引用计划更新 README 与 `docs/CONTEST_SUBMISSION_KIT.md`，提交一个 `T08:` 收尾提交（或在 T06 证据回流提交中引用本清单）。

## README / 比赛包引用计划 / Wiring plan

- README 首屏视觉区在本提交已改为当前浅色空态图（`docs/media/caption-controls-headset.png`）+ 手机伴侣图，并链接本清单；6 张详情图就位后，在 README「Visuals / 界面与素材」区按 detail-01…06 顺序加入画廊（每张 `![描述](./android/assets/store/<file>)`）。
- `docs/CONTEST_SUBMISSION_KIT.md` 第 4 节素材清单已登记本清单；T06 后把复选框逐项勾上并附视频/截图证据位置（私有 QA 笔记不入库）。
- 旧深色三图与旧横幅已 `git mv` 到 `docs/media/archive/` 与 `android/assets/archive/`，README 与比赛包中仅以「v0.2.0 历史素材」身份引用归档路径。

## 本轮（第一轮）完成情况 / Round-1 status

- 已完成：旧图归档与引用改接、本清单、尺寸/数量校验器及 18 个单测中的素材用例、README 视觉区重构、比赛包清单更新。
- 真机待验（随 T06）：`detail-01`…`detail-06` 六张 2560×1440 详情图与 `cat-live-captions`、`cat-galgame`、`cat-full-space` 三张类别截图的拍摄、脱敏、裁切与 `--strict` 全绿。
