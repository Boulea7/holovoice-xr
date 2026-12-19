# HoloVoice XR

[简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [Русский](README.ru.md)

HoloVoice XR 在 PICO Space Pro 上為即時對話加上空間字幕。讓字幕跟隨說話者，在對話檢視中對照兩種語言，或另開視窗閱讀逐字稿，匯出 SRT、WebVTT 或 Markdown。

![頭戴裝置實拍](docs/media/holovoice-xr-preview.webp)

[示範影片與 APK · v0.2.0](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0) · [Releases](https://github.com/Boulea7/holovoice-xr/releases) · [MIT](LICENSE)

## 在頭戴裝置上顯示第一句字幕

**備妥模型後即可離線辨識語音。翻譯需要另外設定服務，初次使用建議先看原文。**

準備 JDK 21、Android SDK 35、ADB、Bash、curl 和 tar。在專案根目錄執行以下指令，將 `SERIAL` 換成 `adb devices` 列出的裝置序號。若已安裝偵錯版 APK，可略過 Gradle 和安裝指令。

```bash
adb devices
serial="SERIAL"
./scripts/push-offline-models.sh --with-aar --download-only
(cd android && ./gradlew :app:assembleDebug)
adb -s "$serial" install -r android/app/build/outputs/apk/debug/app-debug.apk
./scripts/push-offline-models.sh --serial "$serial" --package dev.holovoice.xr.debug
```

允許使用麥克風，選取 **On-Device** 和 **Original Only**，再開啟收音。說一句華語或英語，停頓片刻，核對最後顯示的字幕。關閉 Wi-Fi 後再試一次。

若顯示 **Offline Models Missing**，請檢查套件名稱，傳輸模型後重新開啟應用程式。已簽署的正式版請用 `dev.holovoice.xr`。相機權限可選，關閉相機時可用凝視定位或環形座位圖放置字幕卡。

| On-Device | Phone Mic |
| --- | --- |
| ![On-Device](docs/media/holovoice-xr-poster.png) | ![Phone Mic](docs/media/holovoice-xr-qr-poster.png) |

## 音訊和文字在哪裡處理

裝置以 16 kHz 收音，用 TEN-VAD 或 Silero 偵測語音、X-ASR 串流辨識、SenseVoice 修正辨識結果，再用 CAM++ 擷取 192 維聲紋。可在 **My Voice** 登錄自己的聲音。

若要離線顯示雙語字幕，請在裝置的 `127.0.0.1:8080` 執行 HY-MT1.5-1.8B 等相容的翻譯服務。以下指令會顯示設定說明，可能下載缺少的語音模型，並不會安裝翻譯服務。

```bash
./scripts/push-offline-models.sh --download-only --with-hymt-info
```

使用 **Mac LAN** 前請參閱下方的配對指南。**Phone Mic** 以手機為音源，需要允許瀏覽器使用麥克風。雲端辨識會傳送音訊，遠端翻譯會傳送文字。連線中斷時，緩衝區只能重播最近一秒的音訊。

## 試用桌面服務

下載模型後，準備 Python 3.12、Go 1.24 和 Node.js 22。分別在三個終端機視窗中從專案根目錄執行下列指令。範例僅在本機辨識語音，並關閉翻譯。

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

確認回應含有 `ok: true` 和 `provider: local`，再開啟 Vite 顯示的網址（通常是 `http://127.0.0.1:5176`）測試收音。健康檢查只能確認背景服務有回應。

## 延伸閱讀

- [模型與延遲](docs/OFFLINE_MODELS_AND_LATENCY.md) · [桌面辨識服務](engine/local_asr/README.md)
- [架構與部署](docs/ARCHITECTURE.md) · [配對與服務供應商](docs/PROTOCOL_AND_PROVIDERS.md)
- [參與貢獻](CONTRIBUTING.md) · [CI](.github/workflows/ci.yml) · [Agent Skill](skills/holovoice/SKILL.md) · [PICO Space Program 2026](docs/CONTEST_SUBMISSION_KIT.md)
- 相關專案 · [pico-space-pro-kit](https://github.com/Boulea7/pico-space-pro-kit) · [netsight-mr](https://github.com/Boulea7/netsight-mr) · [gazedrop-xr](https://github.com/Boulea7/gazedrop-xr)
