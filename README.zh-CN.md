# HoloVoice XR

[简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [Русский](README.ru.md)

HoloVoice XR 在 PICO Space Pro 上为实时对话生成空间字幕。用「空间字幕」跟随说话人，用「剧情视图」对照双语，或把「会议纪要」放在独立窗口，导出 SRT、WebVTT 或 Markdown。

![头显实拍](docs/media/holovoice-xr-preview.webp)

[演示视频与 APK · v0.2.0](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0) · [Releases](https://github.com/Boulea7/holovoice-xr/releases) · [MIT](LICENSE)

## 在头显上看到第一条字幕

**准备好模型后，断网也能识别语音。翻译需要另配服务，首次试用建议只看原文。**

准备 JDK 21、Android SDK 35、ADB、Bash、curl 和 tar。在仓库根目录运行以下命令，把 `SERIAL` 换成 `adb devices` 列出的头显序列号。已安装调试版 APK 可跳过 Gradle 和安装命令。

```bash
adb devices
serial="SERIAL"
./scripts/push-offline-models.sh --with-aar --download-only
(cd android && ./gradlew :app:assembleDebug)
adb -s "$serial" install -r android/app/build/outputs/apk/debug/app-debug.apk
./scripts/push-offline-models.sh --serial "$serial" --package dev.holovoice.xr.debug
```

授权麦克风，选择「离线端侧」和「仅原文」，打开收音。说一句普通话或英语，稍作停顿，核对定稿字幕。关闭 Wi-Fi 再试一次。

若提示缺少离线模型，检查包名，推送后重新打开应用。签名发布版请用 `dev.holovoice.xr`。相机权限可选，关闭相机时可用凝视固定或环形座位图放置字幕卡。

| On-Device | Phone Mic |
| --- | --- |
| ![On-Device](docs/media/holovoice-xr-poster.png) | ![Phone Mic](docs/media/holovoice-xr-qr-poster.png) |

## 音频和文字在哪里处理

头显以 16 kHz 采集音频，用 TEN-VAD 或 Silero 检测语音、X-ASR 流式识别、SenseVoice 精修，再用 CAM++ 提取 192 维声纹。可在「我的声纹」录入自己的声音。

要离线显示双语，请在头显的 `127.0.0.1:8080` 运行 HY-MT1.5-1.8B 等兼容翻译服务。以下命令会显示配置说明，可能补下载语音模型，不会安装翻译服务。

```bash
./scripts/push-offline-models.sh --download-only --with-hymt-info
```

使用「Mac算力」前参阅下方配对指南。「手机伴侣麦」让手机充当音源，需要浏览器允许访问麦克风。云端识别会发送音频，远程翻译会发送文字。断线时缓冲区只能回放最近一秒的音频。

## 试用桌面服务

下载完模型后，准备 Python 3.12、Go 1.24 和 Node.js 22。分别在三个终端从仓库根目录运行下列命令。示例只做本机识别，关闭翻译。

```bash
cd engine/local_asr
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements.txt
python worker.py --backend auto --model-dir ~/.cache/holovoice-models --http-port 9489 --ws-port 9490
```

```bash
cd engine
go run ./cmd/holovoice-daemon --provider local --listen 127.0.0.1:9488 --no-mdns \
  --local-asr-url ws://127.0.0.1:9490/ws/asr \
  --local-asr-http-url http://127.0.0.1:9489 --translator none
```

```bash
curl -fsS http://127.0.0.1:9488/api/v1/health
cd web && npm ci && npm run dev
```

检查响应中的 `ok: true` 和 `provider: local`，再打开 Vite 显示的地址（通常是 `http://127.0.0.1:5176`）测试收音。健康检查只能确认守护进程有响应。

## 延伸阅读

- [模型与延迟](docs/OFFLINE_MODELS_AND_LATENCY.md) · [桌面识别服务](engine/local_asr/README.md)
- [架构与部署](docs/ARCHITECTURE.md) · [配对与服务商](docs/PROTOCOL_AND_PROVIDERS.md)
- [参与贡献](CONTRIBUTING.md) · [CI](.github/workflows/ci.yml) · [Agent Skill](skills/holovoice/SKILL.md) · [PICO Space Program 2026](docs/CONTEST_SUBMISSION_KIT.md)
- 相关项目 · [pico-space-pro-kit](https://github.com/Boulea7/pico-space-pro-kit) · [netsight-mr](https://github.com/Boulea7/netsight-mr) · [gazedrop-xr](https://github.com/Boulea7/gazedrop-xr)
