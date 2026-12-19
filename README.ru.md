# HoloVoice XR

[简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [Русский](README.ru.md)

HoloVoice XR выводит субтитры к живой речи на PICO Space Pro. В режиме Spatial MR они следуют за говорящим, в Dialogue можно сравнить оригинал с переводом. В Transcript можно открыть расшифровку в отдельном окне и экспортировать её в SRT, WebVTT или Markdown.

![Запись с гарнитуры](docs/media/holovoice-xr-preview.webp)

[Видео и APK · v0.2.0](https://github.com/Boulea7/holovoice-xr/releases/tag/v0.2.0) · [Releases](https://github.com/Boulea7/holovoice-xr/releases) · [MIT](LICENSE)

## Первые субтитры на гарнитуре

**После загрузки моделей речь можно распознавать без интернета. Для перевода понадобится отдельный сервис. Начните с субтитров на языке оригинала.**

Подготовьте JDK 21, Android SDK 35, ADB, Bash, curl и tar. Выполните команды из корня репозитория, заменив `SERIAL` на серийный номер гарнитуры из вывода `adb devices`. Если отладочный APK уже установлен, пропустите сборку Gradle и установку.

```bash
adb devices
serial="SERIAL"
./scripts/push-offline-models.sh --with-aar --download-only
(cd android && ./gradlew :app:assembleDebug)
adb -s "$serial" install -r android/app/build/outputs/apk/debug/app-debug.apk
./scripts/push-offline-models.sh --serial "$serial" --package dev.holovoice.xr.debug
```

Разрешите доступ к микрофону, выберите **On-Device** и **Original Only**, затем включите микрофон. Произнесите короткую фразу на английском или китайском (путунхуа), сделайте паузу и сверьте итоговый текст с фразой. Повторите с выключенным Wi-Fi.

При сообщении **Offline Models Missing** проверьте имя пакета и заново откройте приложение после копирования моделей. Для подписанной релизной сборки укажите `dev.holovoice.xr`. Можно обойтись без камеры, закрепив карточки взглядом или разместив их на круговой схеме рассадки.

| On-Device | Phone Mic |
| --- | --- |
| ![On-Device](docs/media/holovoice-xr-poster.png) | ![Phone Mic](docs/media/holovoice-xr-qr-poster.png) |

## Где обрабатываются звук и текст

На гарнитуре TEN-VAD или Silero выделяет речь из аудиопотока с частотой 16 кГц. X-ASR распознаёт речь в потоке, SenseVoice уточняет результат, а CAM++ извлекает 192-мерный вектор голоса. В **My Voice** можно зарегистрировать свой голос.

Для перевода без сети запустите на гарнитуре совместимый сервис перевода, например с HY-MT1.5-1.8B, по адресу `127.0.0.1:8080`. Команда ниже выводит инструкцию и может загрузить недостающие речевые модели. Сам сервис перевода она не устанавливает.

```bash
./scripts/push-offline-models.sh --download-only --with-hymt-info
```

Для **Mac LAN** см. инструкцию по сопряжению ниже. В режиме **Phone Mic** источником звука служит телефон. Разрешите браузеру доступ к микрофону. При облачном распознавании провайдер получает звук, при удалённом переводе — текст. После обрыва связи можно воспроизвести лишь последнюю секунду звука из буфера.

## Проверка на компьютере

После загрузки моделей подготовьте Python 3.12, Go 1.24 и Node.js 22. Выполните каждый блок в отдельном терминале из корня репозитория. В этом примере распознавание работает локально, перевод отключён.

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

Проверьте наличие `ok: true` и `provider: local` в ответе, затем откройте адрес из вывода Vite (обычно `http://127.0.0.1:5176`) и проверьте микрофон. Сам ответ подтверждает только доступность демона.

## Материалы

- [Модели и задержка](docs/OFFLINE_MODELS_AND_LATENCY.md) · [Распознавание на компьютере](engine/local_asr/README.md)
- [Архитектура и развёртывание](docs/ARCHITECTURE.md) · [Сопряжение и провайдеры](docs/PROTOCOL_AND_PROVIDERS.md)
- [Участие в разработке](CONTRIBUTING.md) · [CI](.github/workflows/ci.yml) · [Agent Skill](skills/holovoice/SKILL.md) · [PICO Space Program 2026](docs/CONTEST_SUBMISSION_KIT.md)
- Связанные проекты · [pico-space-pro-kit](https://github.com/Boulea7/pico-space-pro-kit) · [netsight-mr](https://github.com/Boulea7/netsight-mr) · [gazedrop-xr](https://github.com/Boulea7/gazedrop-xr)
