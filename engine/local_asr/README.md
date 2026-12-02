# HoloVoice XR Local Open-Source ASR & Speaker Diarization Worker

Lightweight local Python worker (`engine/local_asr/`) consumed by `holovoice-daemon --provider local` over **WebSocket**, **HTTP**, or **UNIX domain socket**.

## Supported Open-Source Backends

1. **`sherpa-onnx` (`--backend sherpa`)** — recommended low-latency on-device stack:
   - **ASR**: `SenseVoiceSmall` (multilingual ZH/EN/JA/KO/YUE + emotion tags) or `Paraformer`
   - **VAD**: `Silero VAD v5` (`silero_vad.onnx`)
   - **Speaker Embeddings**: `3D-Speaker CAM++` (`3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx`) or `WeSpeaker` (`wespeaker_en_voxceleb_resnet34.onnx`)
   - **Online Diarization**: 1.5s sliding window / 0.5s hop cosine-similarity clustering + 400ms flicker hysteresis + near-field self-bias + optional dual-TX stereo L/R split
2. **`faster-whisper` (`--backend faster-whisper`)** — CTranslate2 Whisper (`small` / `large-v3-turbo`)
3. **`whisper.cpp` HTTP Bridge (`--backend whispercpp`)** — forwards PCM16 WAV chunks to an existing `whisper-server` `/inference` endpoint while enriching captions with local online speaker embeddings!
4. **`mock` (`--backend mock`)** — deterministic zero-download backend for offline integration testing.

## Quickstart

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

# 1) Start with sherpa-onnx (SenseVoiceSmall + Silero VAD + 3D-Speaker CAM++)
python3 worker.py \
  --backend sherpa \
  --sensevoice-model /path/to/model.int8.onnx \
  --tokens /path/to/tokens.txt \
  --vad-model /path/to/silero_vad.onnx \
  --speaker-model /path/to/3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx \
  --http-port 9489 \
  --ws-port 9490 \
  --unix-socket /tmp/holovoice-local-asr.sock

# 2) Or bridge directly to a running whisper.cpp server
python3 worker.py \
  --backend whispercpp \
  --whispercpp-url http://127.0.0.1:8080/inference \
  --http-port 9489

# 3) Point holovoice-daemon at the local worker (choose WS, HTTP, or UNIX socket)
holovoice-daemon --provider local --local-asr-url ws://127.0.0.1:9490/ws/asr
# or:
holovoice-daemon --provider local --local-asr-url http://127.0.0.1:9489/v1/transcribe
# or:
holovoice-daemon --provider local --local-asr-url unix:///tmp/holovoice-local-asr.sock
```

## Running Unit Tests (Zero Model Downloads Required)

```bash
python3 -m py_compile diarizer.py worker.py tests/test_worker.py
python3 -m unittest discover -s tests -v
```
