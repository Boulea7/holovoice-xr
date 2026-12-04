# 归档媒体 / Archived Media

本目录存放 HoloVoice XR v0.2.0 时期的旧版视觉素材。它们拍摄/制作于浅色 Cloud Crystal 重构与 T01/T02 空间演出合流之前，画面中是旧的深色密集面板（纯黑圆形关闭钮、深蓝卡加彩色描边、金色弹窗描边、回环地址配对 QR），与当前浅色 UI 语言不一致，因此自 T08 起从 `docs/media/` 与 `android/assets/` 的活动素材位移出归档。

These are legacy v0.2.0 visuals from before the light Cloud Crystal refactor and the T01/T02 spatial-performance merge. They show the old dark dense panel (pure-black round close button, navy cards with colored rims, gold modal rims, loopback-address pairing QR) and no longer match the current light UI. Since T08 they are archived here out of the active media locations.

| 文件 | 原路径 | 说明 |
| --- | --- | --- |
| `holovoice-xr-preview-v0.2.0-dark.webp` | `docs/media/holovoice-xr-preview.webp` | 960×540 旧深色面板 VR 实拍动画预览，曾嵌在 README 首屏；对应 Release v0.2.0 的 `holovoice-xr-showcase.mp4` |
| `holovoice-xr-poster-v0.2.0-dark.png` | `docs/media/holovoice-xr-poster.png` | 1920×1080 旧深色「正在聆听」面板实拍 |
| `holovoice-xr-qr-poster-v0.2.0-dark.png` | `docs/media/holovoice-xr-qr-poster.png` | 1920×1080 旧深色手机伴侣 QR 弹窗（QR 与地址已模糊处理；内容为回环地址，T03/T13 后由局域网可达基址替代） |
| `android/assets/archive/banner-wide-v0.2.0-dark-2560x1440.png` | `android/assets/banner-wide-2560x1440.png` | 2560×1440 旧深色 Vibe Lab 宽横幅合成图 |
| `android/assets/archive/banner-square-v0.2.0-dark-1024x1024.png` | `android/assets/banner-square-1024x1024.png` | 1024×1024 旧深色方形横幅合成图 |

归档素材保留用于历史对照与 v0.2.0 Release 页面的一致性；新的商店详情图与截图清单见 [`../../../store/ASSET_MANIFEST.md`](../../../store/ASSET_MANIFEST.md)。任何对外新素材不得继续使用这些旧图作为当前界面证据。所有归档图均已做隐私脱敏（配对 QR、临时地址、配对码模糊）；如重新发布，仍需运行 `make audit` 与人工脱敏复核。
