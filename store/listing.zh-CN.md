# HoloVoice XR — PICO 商店字段草案（简体中文 / 国区）

> 用途：PICO 国区开发者后台「HoloVoice XR」应用条目字段草稿（T07 交付物）。带 `【…】` 的值为提交前必须由运营主体替换的占位符（主体名称、隐私 URL、联系邮箱）。字段键与 [`listing.en.md`](./listing.en.md) 一一对应，由 `store/validate_store.py` 校验双语键一致性。素材规格与拍摄清单见 `ASSET_MANIFEST.md`（T08）；隐私政策正文见 [`../docs/PRIVACY.md`](../docs/PRIVACY.md)，托管步骤见 [`PRIVACY_HOSTING.md`](./PRIVACY_HOSTING.md)。
>
> 合规提示：本草案只描述仓库中已实现的能力；T01/T02 的「多人贴人锚定 galgame 卡」与 T08 的 6 张详情图以 T06 真机验收结论为准，提交商店前需把真机证据与最终素材补齐。模型需按 [`../docs/OFFLINE_MODELS_AND_LATENCY.md`](../docs/OFFLINE_MODELS_AND_LATENCY.md) 下载并推送到头显（当前为脚本+ADB 路径，应用内模型管理在后续版本提供）。

## 字段表 / Field sheet

| 键 key | 字段 | 内容 value |
| --- | --- | --- |
| `app_name` | 应用名称 | HoloVoice XR |
| `subtitle` | 副标题（一句话） | 空间分人实时字幕与中英双语翻译 |
| `short_description` | 短描述（商店列表页） | 戴起 PICO Space Pro，面前的人开口说话，双语字幕就稳稳落在他下方；端侧离线识别、192 维声纹分人、Mac 算力与手机伴侣麦可选。 |
| `full_description` | 详细描述 | 见下方「商店正文」 |
| `keywords` | 关键词（逗号分隔） | 实时字幕, 语音转写, 中英翻译, 会议纪要, 听障辅助, 空间计算, PICO, 离线识别, 说话人区分, 声纹 |
| `category` | 分类 | 效率 / 工具（生产力） |
| `pricing` | 价格 | 免费（开源 MIT，无内购、无订阅） |
| `privacy_url` | 隐私政策 URL | `【https://your-domain/privacy，托管 docs/PRIVACY.md 后替换】` |
| `support_url` | 支持/反馈 URL | https://github.com/Boulea7/holovoice-xr/issues |
| `repository_url` | 开源仓库 | https://github.com/Boulea7/holovoice-xr |
| `contact_email` | 联系邮箱 | `【privacy@your-domain】` |
| `operator_name` | 运营主体 | `【与 PICO 开发者账号一致的法定名称】` |
| `permission_summary` | 权限说明（审核用） | 麦克风：实时语音转写（仅在开始字幕后采集，可随时停止）；相机：人脸追踪以实现字幕空间锚定（可跳过，提供手动定位）；空间/眼部追踪：本地位姿与注视交互；通知：麦克风前台服务状态；网络：局域网配对与可选云端服务。无账号、无广告、无分析 SDK。 |
| `data_collection_summary` | 数据收集声明 | 端侧模式下音频与字幕不离开头显；声纹为 192 维向量，存于应用私有目录且不参与备份；可选 Mac 局域网守护在用户自有电脑存储字幕与声纹；仅在用户主动配置时向第三方云服务商发送音频/文本。详见隐私政策。 |
| `release_notes` | 版本说明（当前 v0.2.0 对应包） | 端侧 sherpa-onnx 中英离线 ASR 与 SenseVoice 二遍识别、CAM++ 192 维声纹分人；四级算力路由（端侧/Mac 局域网/手机伴侣/云端）；全空间说话人锚定与四种定位模式；SRT/VTT/Markdown 导出与系统文档选择器；中英双语界面；浅色 Cloud Crystal 视觉。 |
| `content_rating` | 内容分级 | 全年龄（无暴力、色情、赌博、UGC 公开传播；字幕内容来自用户自身环境语音） |
| `assets_required` | 必备素材 | 1024×1024 图标（已在包内）；2560×1440 详情图 6 张（配对、分人锚定、双语对话、导出、离线、设置）；四类截图（空态/直播字幕/对话演出/全空间）；清单与状态见 `ASSET_MANIFEST.md` |
| `model_distribution_note` | 模型分发说明 | 约 315 MB 识别模型与 38 MB 原生库不随包分发，需按文档脚本下载并推送；应用内模型下载管理为后续版本能力；HY-MT1.5-1.8B 翻译模型许可对欧盟/英国/韩国有限制。 |

## 商店正文 / Store copy

### 一句话介绍

HoloVoice XR 把身边的谈话变成落在说话人下方的中英双语字幕，专为 PICO Space Pro 的空间显示设计。

### 它能做什么

- **走到面前，字幕贴人**：全空间模式根据相机人脸追踪与语音活动关联，把双语字幕卡锚定在当前说话人胸前上方；支持人脸追踪、注视钉选、径向座次、底部跟随四种定位方式，锚定抖动经 One-Euro 滤波与死区抑制。
- **中英双语，离线可用**：头显内置 sherpa-onnx 静态原生运行时（arm64-v8a，16 KB 对齐），TEN-VAD/Silero 端点检测、X-ASR 480ms 中英流式识别与 SenseVoice 多语种二遍精修；可选 CAM++ 192 维声纹区分「我」与对话者。模型就位后飞行模式也能转写。
- **四级算力，按需选择**：Tier 1 端侧纯离线；Tier 2 同一局域网的 Mac/PC 守护（Go + Python worker，mDNS 发现、六位配对码、Bearer 鉴权、SQLite 持久化）；Tier 3 手机浏览器零安装伴侣麦，把手机放在桌上拾音并同步双语镜像；Tier 4 可选 OpenAI Realtime、火山引擎豆包、Deepgram 云端识别与多种翻译后端。
- **会议与导出**：独立转录窗支持搜索、过滤、说话人重命名；导出 SRT、WebVTT、Markdown，经 Android 系统文档选择器保存；对话视图提供打字机演出、说话人色徽、双语行与金句收藏。
- **隐私优先**：默认采集源使用 `UNPROCESSED`，避免通信波束消掉面前对话者；没有账号、广告与分析 SDK；`allowBackup=false`；声纹可在应用内清除，卸载即删除全部数据。完整说明见隐私政策。
- **中英双语界面**：跟随系统语言提供简体中文与英文资源；浅色 Cloud Crystal 玻璃视觉，适配 PICO OS 6 空间 Compose。

### 使用前提

1. PICO Space Pro（PICO OS 6），arm64-v8a。
2. 端侧离线识别需先按文档运行 `scripts/push-offline-models.sh` 下载模型并推送到头显（约 315 MB）；模型缺失时应用显示明确的缺失态与引导。
3. 局域网/Mac 算力需在同一 Wi-Fi 下运行 HoloVoice 守护；云端能力需自备服务商密钥。
4. 相机权限仅用于空间锚定，可跳过；麦克风权限是字幕功能的必要权限。

### 开源

HoloVoice XR 以 MIT 许可证公开全部源码（Go 守护、Python worker、Kotlin Compose 头显应用、React Web 客户端），欢迎审计与贡献。

---

*本字段草案由分区 D（T07）生成；提交前请完成：替换全部占位符、运营主体与合规审阅、托管隐私政策 URL、按 `ASSET_MANIFEST.md` 补齐 T06 真机素材。*
