# HoloVoice XR Local Open-Source ASR & 192-dim CAM++ Speaker Worker

Production local Python worker (`engine/local_asr/`) consumed by `holovoice-daemon --provider local` over **WebSocket**, **HTTP**, or **UNIX domain socket**.

## Supported Real Backends (Zero Mock Default)

1. **`sherpa-onnx` (`--backend sherpa`, preferred in `--backend auto`)**:
   - **VAD Utterance Buffering**: `TEN VAD` (`ten-vad.onnx`) or `Silero VAD v5` (`silero_vad_v5.onnx`) buffers streaming PCM chunks into full utterances before running offline recognition (plus throttled partials) inside a `ThreadPoolExecutor`.
   - **ASR**: `SenseVoiceSmall` (multilingual ZH/EN/JA/KO/YUE + emotion), `Streaming Zipformer` (480ms ZH-EN + punctuation), or `Paraformer`.
   - **Unified Speaker Embeddings**: `3D-Speaker CAM++` (`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`, **192-dim** L2-normalized vectors shared with Go `holovoice-daemon` SQLite and Space Pro on-device Android).
2. **`mlx-whisper` (`--backend mlx-whisper`)** — native Apple Silicon MLX Whisper inference.
3. **`faster-whisper` (`--backend faster-whisper`)** — CTranslate2 Whisper (`small` / `large-v3-turbo`).
4. **`whisper.cpp` HTTP Bridge (`--backend whispercpp`)** — bridges VAD-buffered utterances to a local `whisper-server` `/inference` endpoint.

## Quickstart

Models are auto-discovered from `~/.cache/holovoice-models/` (or `--model-dir`):

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

# 1) Auto-detect models in ~/.cache/holovoice-models/ and start HTTP (:9489) + WS (:9490)
python3 worker.py --backend auto --model-dir ~/.cache/holovoice-models --http-port 9489 --ws-port 9490

# 2) Start Go holovoice-daemon pointing at the worker
holovoice-daemon --provider local --local-asr-url ws://127.0.0.1:9490/ws/asr --local-asr-http-url http://127.0.0.1:9489
```

## Running Unit Tests

```bash
python3 -B -m py_compile diarizer.py worker.py tests/test_worker.py
python3 -B -m unittest discover -s tests -v
```
