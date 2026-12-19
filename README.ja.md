# HoloVoice XR

[简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [Русский](README.ru.md)

PICO Space Pro で会話をリアルタイムに字幕化します。Spatial MR では話者に合わせて字幕を配置し、Dialogue では原文と訳文を並べて読めます。Transcript は別ウィンドウで開け、SRT、WebVTT、Markdown で書き出せます。

![ヘッドセットでの撮影映像](docs/media/holovoice-xr-preview.webp)

[紹介動画と APK · v0.2.0](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0) · [Releases](https://github.com/Boulea7/holovoice-xr/releases) · [MIT](LICENSE)

## ヘッドセットで字幕を表示する

**モデルを準備すれば音声認識はオフラインで動作します。翻訳には別途サービスが必要なので、まずは原文だけで試します。**

JDK 21、Android SDK 35、ADB、Bash、curl、tar を用意します。リポジトリのルートで、`SERIAL` を `adb devices` に表示された端末のシリアル番号に置き換えて実行してください。デバッグ版 APK をインストール済みなら Gradle とインストールの手順は省けます。

```bash
adb devices
serial="SERIAL"
./scripts/push-offline-models.sh --with-aar --download-only
(cd android && ./gradlew :app:assembleDebug)
adb -s "$serial" install -r android/app/build/outputs/apk/debug/app-debug.apk
./scripts/push-offline-models.sh --serial "$serial" --package dev.holovoice.xr.debug
```

マイクへのアクセスを許可し、**On-Device** と **Original Only** を選んでマイクをオンにします。中国語（普通話）か英語で短く話し、少し間を置いて確定した字幕を確認します。Wi-Fi を切ってもう一度試してください。

**Offline Models Missing** と表示されたらパッケージ名を確認し、モデル転送後にアプリを開き直してください。署名済みのリリース版には `dev.holovoice.xr` を使います。カメラを許可しなくても、視線で位置を固定したり、円形の座席表で字幕を配置したりできます。

| On-Device | Phone Mic |
| --- | --- |
| ![On-Device](docs/media/holovoice-xr-poster.png) | ![Phone Mic](docs/media/holovoice-xr-qr-poster.png) |

## 音声とテキストの処理先

端末では 16 kHz の音声から TEN-VAD または Silero が発話を検出し、X-ASR が逐次認識した結果を SenseVoice が補正します。CAM++ は 192 次元の声紋を抽出します。自分の声は **My Voice** で登録できます。

オフラインで訳文も表示するには、端末の `127.0.0.1:8080` で HY-MT1.5-1.8B などに対応する翻訳サービスを起動します。次のコマンドは設定手順を表示します。不足している音声モデルはダウンロードしますが、翻訳サービスはインストールしません。

```bash
./scripts/push-offline-models.sh --download-only --with-hymt-info
```

**Mac LAN** を使う場合は下記のペアリング手順を参照してください。**Phone Mic** でスマートフォンを音源にするには、ブラウザーでマイクの使用を許可します。クラウド認識では音声が、リモート翻訳ではテキストが外部に送られます。切断時に再生できるのは直前の 1 秒分だけです。

## デスクトップで試す

モデルのダウンロード後に Python 3.12、Go 1.24、Node.js 22 を用意します。以下の各ブロックを別々のターミナルで、リポジトリのルートから実行します。この例ではローカルで音声認識を行い、翻訳は無効にします。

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

応答に `ok: true` と `provider: local` が含まれることを確認し、Vite が表示する URL（通常は `http://127.0.0.1:5176`）を開いてマイクを試します。ヘルスチェックだけでわかるのはデーモンが応答することまでです。

## 関連資料

- [モデルと遅延](docs/OFFLINE_MODELS_AND_LATENCY.md) · [デスクトップの音声認識](engine/local_asr/README.md)
- [構成と導入](docs/ARCHITECTURE.md) · [ペアリングとプロバイダー](docs/PROTOCOL_AND_PROVIDERS.md)
- [開発への参加](CONTRIBUTING.md) · [CI](.github/workflows/ci.yml) · [Agent Skill](skills/holovoice/SKILL.md) · [PICO Space Program 2026](docs/CONTEST_SUBMISSION_KIT.md)
- 関連プロジェクト · [pico-space-pro-kit](https://github.com/Boulea7/pico-space-pro-kit) · [netsight-mr](https://github.com/Boulea7/netsight-mr) · [gazedrop-xr](https://github.com/Boulea7/gazedrop-xr)
