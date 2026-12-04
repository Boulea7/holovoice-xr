#!/usr/bin/env python3
"""HoloVoice XR local production ASR & unified 192-dim CAM++ speaker diarization worker.

Integrates real local speech stacks (ZERO mock default!):
  - sherpa-onnx: TEN VAD / Silero VAD v5 utterance buffering + SenseVoiceSmall / Paraformer /
    Streaming Zipformer + 3D-Speaker CAM++ 192-dim speaker embeddings
  - mlx-whisper: Apple Silicon MLX native Whisper inference
  - faster-whisper: CTranslate2 local Whisper inference
  - whisper.cpp: HTTP /inference bridge

All ASR & CAM++ inference executes inside a ThreadPoolExecutor so WebSocket audio ingestion
never stalls, and Silero/TEN VAD buffers full utterances cleanly instead of calling
OfflineRecognizer on 100ms chunks!

Transports exposed for Go holovoice-daemon (--provider local):
  - HTTP: GET /health, POST /v1/transcribe, POST /v1/embed, POST /v1/enroll
  - WebSocket: ws://127.0.0.1:<ws-port>/ws/asr
  - UNIX Domain Socket: --unix-socket /tmp/holovoice-local-asr.sock (NDJSON streaming)
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import concurrent.futures
import io
import json
import os
import re
import socketserver
import threading
import time
import urllib.request
import uuid
import wave
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, List, Optional, Sequence, Tuple

from diarizer import (
    CAMPLUSPLUS_DIM,
    DEFAULT_MODEL_DIR,
    OnlineSpeakerDiarizer,
    SherpaSpeakerEmbedder,
    compute_energy_db,
    floats_to_pcm16,
    pcm16_to_floats,
)


def wrap_pcm16_as_wav(pcm: bytes, sample_rate: int = 16000, channels: int = 1) -> bytes:
    """Wrap raw signed 16-bit LE PCM into an in-memory RIFF/WAV buffer."""
    buf = io.BytesIO()
    with wave.open(buf, "wb") as wf:
        wf.setnchannels(channels)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(pcm)
    return buf.getvalue()


def encode_multipart_wav(wav_bytes: bytes, fields: Optional[Dict[str, str]] = None) -> Tuple[bytes, str]:
    """Build a multipart/form-data request body for whisper.cpp /inference without external packages."""
    boundary = f"----HoloVoiceBoundary{uuid.uuid4().hex}"
    parts = bytearray()
    for key, val in (fields or {}).items():
        parts.extend(f"--{boundary}\r\n".encode("ascii"))
        parts.extend(f'Content-Disposition: form-data; name="{key}"\r\n\r\n{val}\r\n'.encode("utf-8"))
    parts.extend(f"--{boundary}\r\n".encode("ascii"))
    parts.extend(b'Content-Disposition: form-data; name="file"; filename="chunk.wav"\r\n')
    parts.extend(b"Content-Type: audio/wav\r\n\r\n")
    parts.extend(wav_bytes)
    parts.extend(f"\r\n--{boundary}--\r\n".encode("ascii"))
    return bytes(parts), f"multipart/form-data; boundary={boundary}"


# Stable non-speech event ids shared with the Android SenseVoiceTags vocabulary
# and the Go hub.NormalizeEventIDs (contract C-T24). SenseVoice emits raw tags
# such as <|Laughter|>/<|Applause|>/<|BGM|>; sherpa-onnx exposes them separately
# as res.event, and older builds may only embed them in res.text.
STABLE_EVENT_IDS = (
    "laughter",
    "applause",
    "music",
    "cough",
    "cry",
    "breath",
    "audio_event",
    "other",
)
_EVENT_ALIASES = {
    "bgm": "music",
    "aed": "audio_event",
    "event_unk": "other",
}


def normalize_event_id(raw: Optional[str]) -> str:
    """Map one raw SenseVoice event token to a stable id; "" when not a badge."""
    if not raw:
        return ""
    token = raw.strip().lower()
    if token.startswith("<|") and token.endswith("|>"):
        token = token[2:-2].strip().lower()
    if token in STABLE_EVENT_IDS:
        return token
    return _EVENT_ALIASES.get(token, "")


def normalize_event_ids(values: Sequence[Optional[str]]) -> List[str]:
    """Normalize and de-duplicate event tokens preserving first-seen order."""
    seen = set()
    out: List[str] = []
    for value in values:
        event_id = normalize_event_id(value)
        if event_id and event_id not in seen:
            seen.add(event_id)
            out.append(event_id)
    return out


_SENSEVOICE_TAG_RE = re.compile(r"<\|([^|]+)\|>")


def extract_embedded_event_tags(text: str) -> List[str]:
    """Return raw inner tokens of SenseVoice tags embedded in recognition text."""
    if not text:
        return []
    return [match.group(1).strip() for match in _SENSEVOICE_TAG_RE.finditer(text)]


@dataclass
class RecognitionResult:
    text: str
    lang: str = "en"
    emotion: str = ""
    events: List[str] = field(default_factory=list)
    confidence: float = 0.90
    is_final: bool = True


class ASRBackend:
    """Base interface for real local ASR backends."""

    name: str = "base"

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        raise NotImplementedError


def discover_local_models(model_dir: str = "") -> Dict[str, str]:
    """Auto-discover verified offline models downloaded in ~/.cache/holovoice-models/."""
    base = os.path.expanduser(model_dir or os.environ.get("HOLOVOICE_MODEL_DIR", "") or DEFAULT_MODEL_DIR)
    found: Dict[str, str] = {"model_dir": base}

    # VAD: prefer TEN VAD (ten-vad.onnx), then Silero VAD v5 (silero_vad_v5.onnx / silero_vad.onnx)
    for fname in ("ten-vad.onnx", "silero_vad_v5.onnx", "silero_vad.onnx"):
        p = os.path.join(base, fname)
        if os.path.isfile(p):
            found["vad_model"] = p
            break

    # 2nd-pass multilingual SenseVoiceSmall int8
    sv_dir = os.path.join(base, "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09")
    sv_model = os.path.join(sv_dir, "model.int8.onnx")
    sv_tokens = os.path.join(sv_dir, "tokens.txt")
    if os.path.isfile(sv_model) and os.path.isfile(sv_tokens):
        found["sensevoice_model"] = sv_model
        found["tokens"] = sv_tokens

    # Streaming bilingual zipformer transducer (480ms)
    zf_dir = os.path.join(base, "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05")
    zf_enc = os.path.join(zf_dir, "encoder.int8.onnx")
    zf_dec = os.path.join(zf_dir, "decoder.onnx")
    zf_join = os.path.join(zf_dir, "joiner.int8.onnx")
    zf_tok = os.path.join(zf_dir, "tokens.txt")
    if all(os.path.isfile(x) for x in (zf_enc, zf_dec, zf_join, zf_tok)):
        found["zipformer_encoder"] = zf_enc
        found["zipformer_decoder"] = zf_dec
        found["zipformer_joiner"] = zf_join
        found["zipformer_tokens"] = zf_tok

    # Bilingual 192-dim 3D-Speaker CAM++
    campp = os.path.join(base, "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx")
    if os.path.isfile(campp):
        found["speaker_model"] = campp

    return found


def build_sherpa_vad(vad_model: str, sample_rate: int = 16000) -> Tuple[Any, str]:
    """Instantiate a sherpa-onnx TEN VAD or Silero VAD v5 detector if available."""
    if not vad_model or not os.path.isfile(vad_model):
        return None, "energy-hangover"
    try:
        import sherpa_onnx  # type: ignore

        vad_cfg = sherpa_onnx.VadModelConfig()
        vad_cfg.sample_rate = sample_rate
        fname = os.path.basename(vad_model).lower()
        if "ten" in fname and hasattr(vad_cfg, "ten_vad"):
            vad_cfg.ten_vad.model = vad_model
            vad_cfg.ten_vad.threshold = 0.5
            vad_cfg.ten_vad.min_silence_duration = 0.40
            vad_cfg.ten_vad.min_speech_duration = 0.25
            vad_cfg.ten_vad.window_size = 256
            return sherpa_onnx.VoiceActivityDetector(vad_cfg, buffer_size_in_seconds=30), "ten-vad"
        vad_cfg.silero_vad.model = vad_model
        vad_cfg.silero_vad.threshold = 0.5
        vad_cfg.silero_vad.min_silence_duration = 0.40
        vad_cfg.silero_vad.min_speech_duration = 0.25
        vad_cfg.silero_vad.window_size = 512
        return sherpa_onnx.VoiceActivityDetector(vad_cfg, buffer_size_in_seconds=30), "silero-vad-v5"
    except Exception:
        return None, "energy-hangover"


@dataclass
class BufferedUtterance:
    utterance_id: str
    pcm: bytes
    is_final: bool
    start_ms: int
    end_ms: int
    duration_ms: int


class VadUtteranceBuffer:
    """Per-stream Silero/TEN VAD utterance buffer that accumulates raw streaming PCM chunks
    into full speech utterances (plus throttled partial snapshots) so OfflineRecognizer is
    NEVER called on raw 100ms chunks or silence!"""

    def __init__(
        self,
        vad_model: str = "",
        sample_rate: int = 16000,
        speech_threshold_db: float = -42.0,
        min_speech_ms: int = 250,
        silence_hangover_ms: int = 420,
        max_utterance_ms: int = 12000,
        partial_interval_ms: int = 600,
        pre_roll_ms: int = 200,
    ) -> None:
        self.sample_rate = sample_rate
        self.speech_threshold_db = speech_threshold_db
        self.min_speech_ms = min_speech_ms
        self.silence_hangover_ms = silence_hangover_ms
        self.max_utterance_ms = max_utterance_ms
        self.partial_interval_ms = partial_interval_ms
        self.pre_roll_samples = int(sample_rate * pre_roll_ms / 1000)

        self._vad, self.vad_name = build_sherpa_vad(vad_model, sample_rate=sample_rate)
        self._pre_roll: List[float] = []
        self._active_samples: List[float] = []
        self._in_speech = False
        self._silence_ms = 0
        self._utt_id = ""
        self._utt_start_ms = 0
        self._last_partial_ms = 0
        self._utt_seq = 0

    def accept_pcm(self, pcm: bytes, now_ms: Optional[int] = None) -> List[BufferedUtterance]:
        """Feed a streaming PCM16 chunk and return any ready partial or finalized utterances."""
        samples = pcm16_to_floats(pcm)
        if not samples:
            return []
        ts = now_ms if now_ms is not None else int(time.time() * 1000)
        chunk_ms = max(1, int(len(samples) * 1000 / self.sample_rate))
        events: List[BufferedUtterance] = []

        if self._vad is not None:
            self._vad.accept_waveform(samples)
            is_speech = bool(self._vad.is_speech_detected())
            if is_speech and not self._in_speech:
                self._in_speech = True
                self._utt_seq += 1
                self._utt_id = f"local-{self._utt_seq}-{uuid.uuid4().hex[:6]}"
                self._utt_start_ms = ts - int(len(self._pre_roll) * 1000 / self.sample_rate)
                self._last_partial_ms = ts
                self._active_samples = list(self._pre_roll)
            if self._in_speech:
                self._active_samples.extend(samples)
            else:
                self._append_preroll(samples)

            # Drain finalized VAD segments emitted when Silero/TEN VAD detects end of speech.
            drained = False
            while not self._vad.empty():
                seg_samples = list(self._vad.front.samples)
                self._vad.pop()
                drained = True
                dur_ms = int(len(seg_samples) * 1000 / self.sample_rate)
                if dur_ms >= self.min_speech_ms:
                    utt_id = self._utt_id or f"local-{self._next_seq()}-{uuid.uuid4().hex[:6]}"
                    start_ms = self._utt_start_ms or (ts - dur_ms)
                    events.append(
                        BufferedUtterance(
                            utterance_id=utt_id,
                            pcm=floats_to_pcm16(seg_samples),
                            is_final=True,
                            start_ms=start_ms,
                            end_ms=ts,
                            duration_ms=dur_ms,
                        )
                    )
                self._reset_active()

            if not drained and self._in_speech:
                dur_ms = int(len(self._active_samples) * 1000 / self.sample_rate)
                if dur_ms >= self.max_utterance_ms:
                    events.append(self._finalize_active(ts))
                elif dur_ms >= 500 and (ts - self._last_partial_ms) >= self.partial_interval_ms:
                    self._last_partial_ms = ts
                    events.append(
                        BufferedUtterance(
                            utterance_id=self._utt_id,
                            pcm=floats_to_pcm16(self._active_samples),
                            is_final=False,
                            start_ms=self._utt_start_ms,
                            end_ms=ts,
                            duration_ms=dur_ms,
                        )
                    )
            return events

        # Energy + silence-hangover utterance buffer (used when no ONNX VAD model file is supplied).
        energy_db = compute_energy_db(samples)
        voiced = energy_db >= self.speech_threshold_db

        if voiced:
            if not self._in_speech:
                self._in_speech = True
                self._utt_seq += 1
                self._utt_id = f"local-{self._utt_seq}-{uuid.uuid4().hex[:6]}"
                self._utt_start_ms = ts - int(len(self._pre_roll) * 1000 / self.sample_rate)
                self._last_partial_ms = ts
                self._active_samples = list(self._pre_roll)
            self._silence_ms = 0
            self._active_samples.extend(samples)
            dur_ms = int(len(self._active_samples) * 1000 / self.sample_rate)
            if dur_ms >= self.max_utterance_ms:
                events.append(self._finalize_active(ts))
            elif dur_ms >= 500 and (ts - self._last_partial_ms) >= self.partial_interval_ms:
                self._last_partial_ms = ts
                events.append(
                    BufferedUtterance(
                        utterance_id=self._utt_id,
                        pcm=floats_to_pcm16(self._active_samples),
                        is_final=False,
                        start_ms=self._utt_start_ms,
                        end_ms=ts,
                        duration_ms=dur_ms,
                    )
                )
        else:
            if self._in_speech:
                self._active_samples.extend(samples)
                self._silence_ms += chunk_ms
                if self._silence_ms >= self.silence_hangover_ms:
                    dur_ms = int(len(self._active_samples) * 1000 / self.sample_rate)
                    if dur_ms >= self.min_speech_ms:
                        events.append(self._finalize_active(ts))
                    else:
                        self._reset_active()
            else:
                self._append_preroll(samples)
        return events

    def flush(self, now_ms: Optional[int] = None) -> List[BufferedUtterance]:
        """Force-finalize any currently buffered speech utterance (e.g. on audio.commit / disconnect)."""
        ts = now_ms if now_ms is not None else int(time.time() * 1000)
        events: List[BufferedUtterance] = []
        if self._vad is not None:
            self._vad.flush()
            while not self._vad.empty():
                seg_samples = list(self._vad.front.samples)
                self._vad.pop()
                dur_ms = int(len(seg_samples) * 1000 / self.sample_rate)
                if dur_ms >= self.min_speech_ms:
                    utt_id = self._utt_id or f"local-{self._next_seq()}-{uuid.uuid4().hex[:6]}"
                    events.append(
                        BufferedUtterance(
                            utterance_id=utt_id,
                            pcm=floats_to_pcm16(seg_samples),
                            is_final=True,
                            start_ms=self._utt_start_ms or (ts - dur_ms),
                            end_ms=ts,
                            duration_ms=dur_ms,
                        )
                    )
            self._reset_active()
            return events

        if self._in_speech and self._active_samples:
            dur_ms = int(len(self._active_samples) * 1000 / self.sample_rate)
            if dur_ms >= self.min_speech_ms:
                events.append(self._finalize_active(ts))
            else:
                self._reset_active()
        return events

    def _append_preroll(self, samples: Sequence[float]) -> None:
        self._pre_roll.extend(samples)
        if len(self._pre_roll) > self.pre_roll_samples:
            self._pre_roll = self._pre_roll[-self.pre_roll_samples :]

    def _next_seq(self) -> int:
        self._utt_seq += 1
        return self._utt_seq

    def _finalize_active(self, ts: int) -> BufferedUtterance:
        dur_ms = int(len(self._active_samples) * 1000 / self.sample_rate)
        utt = BufferedUtterance(
            utterance_id=self._utt_id or f"local-{self._next_seq()}-{uuid.uuid4().hex[:6]}",
            pcm=floats_to_pcm16(self._active_samples),
            is_final=True,
            start_ms=self._utt_start_ms or (ts - dur_ms),
            end_ms=ts,
            duration_ms=dur_ms,
        )
        self._reset_active()
        return utt

    def _reset_active(self) -> None:
        self._active_samples = []
        self._in_speech = False
        self._silence_ms = 0
        self._utt_id = ""
        self._utt_start_ms = 0
        self._last_partial_ms = 0


class SherpaOnnxBackend(ASRBackend):
    """sherpa-onnx backend supporting SenseVoiceSmall / Paraformer / Streaming Zipformer."""

    name = "sherpa-onnx"

    def __init__(
        self,
        tokens: str = "",
        sensevoice_model: str = "",
        paraformer_model: str = "",
        zipformer_encoder: str = "",
        zipformer_decoder: str = "",
        zipformer_joiner: str = "",
        zipformer_tokens: str = "",
        num_threads: int = 2,
        provider: str = "cpu",
    ) -> None:
        import sherpa_onnx  # type: ignore

        self._offline_recognizer = None
        self._online_recognizer = None

        if sensevoice_model and tokens:
            self._offline_recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
                model=sensevoice_model,
                tokens=tokens,
                num_threads=num_threads,
                use_itn=True,
                provider=provider,
            )
        elif paraformer_model and tokens:
            self._offline_recognizer = sherpa_onnx.OfflineRecognizer.from_paraformer(
                paraformer=paraformer_model,
                tokens=tokens,
                num_threads=num_threads,
                provider=provider,
            )

        if zipformer_encoder and zipformer_decoder and zipformer_joiner and zipformer_tokens:
            self._online_recognizer = sherpa_onnx.OnlineRecognizer.from_transducer(
                tokens=zipformer_tokens,
                encoder=zipformer_encoder,
                decoder=zipformer_decoder,
                joiner=zipformer_joiner,
                num_threads=num_threads,
                provider=provider,
            )

        if self._offline_recognizer is None and self._online_recognizer is None:
            raise ValueError(
                "Provide SenseVoice/Paraformer (--sensevoice-model + --tokens) or Streaming Zipformer "
                "models (auto-discovered in ~/.cache/holovoice-models/) for sherpa backend"
            )

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        samples = pcm16_to_floats(pcm)
        if not samples:
            return RecognitionResult(text="")

        if self._offline_recognizer is not None:
            stream = self._offline_recognizer.create_stream()
            stream.accept_waveform(sample_rate, samples)
            self._offline_recognizer.decode_stream(stream)
            res = stream.result
            lang = getattr(res, "lang", "") or ""
            emotion = getattr(res, "emotion", "") or ""
            raw_event = getattr(res, "event", "") or ""
            text = (res.text or "").strip()
            clean_lang = lang.lstrip("<|").rstrip("|>").lower() or detect_script_lang(text)
            clean_emotion = emotion.lstrip("<|").rstrip("|>").lower()
            events = normalize_event_ids([raw_event])
            # Defensive fallback: some builds only carry the tags inside the text.
            if not events:
                embedded = extract_embedded_event_tags(text)
                if embedded:
                    events = normalize_event_ids(embedded)
            return RecognitionResult(
                text=text,
                lang=clean_lang,
                emotion=clean_emotion,
                events=events,
                confidence=0.93,
                is_final=True,
            )

        # Fallback to streaming zipformer online recognizer if only zipformer is present.
        stream = self._online_recognizer.create_stream()
        stream.accept_waveform(sample_rate, samples)
        stream.accept_waveform(sample_rate, [0.0] * int(sample_rate * 0.3))
        stream.input_finished()
        while self._online_recognizer.is_ready(stream):
            self._online_recognizer.decode_stream(stream)
        text = (self._online_recognizer.get_result(stream) or "").strip()
        return RecognitionResult(
            text=text,
            lang=detect_script_lang(text),
            confidence=0.90,
            is_final=True,
        )


class FasterWhisperBackend(ASRBackend):
    """Real faster-whisper (CTranslate2) local ASR backend."""

    name = "faster-whisper"

    def __init__(self, model_size: str = "small", device: str = "auto", compute_type: str = "int8") -> None:
        from faster_whisper import WhisperModel  # type: ignore

        self._model = WhisperModel(model_size, device=device, compute_type=compute_type)

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        wav_bytes = wrap_pcm16_as_wav(pcm, sample_rate=sample_rate, channels=1)
        segments, info = self._model.transcribe(io.BytesIO(wav_bytes), vad_filter=False)
        text = " ".join(seg.text.strip() for seg in segments if seg.text.strip()).strip()
        lang = getattr(info, "language", "") or detect_script_lang(text)
        prob = float(getattr(info, "language_probability", 0.90) or 0.90)
        return RecognitionResult(text=text, lang=lang, confidence=round(prob, 2), is_final=True)


class MlxWhisperBackend(ASRBackend):
    """Real Apple Silicon mlx-whisper local ASR backend."""

    name = "mlx-whisper"

    def __init__(self, model_repo: str = "mlx-community/whisper-large-v3-turbo") -> None:
        import mlx_whisper  # type: ignore
        import numpy as np  # type: ignore

        self._mlx_whisper = mlx_whisper
        self._np = np
        self.model_repo = model_repo

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        samples = pcm16_to_floats(pcm)
        if not samples:
            return RecognitionResult(text="")
        audio_arr = self._np.asarray(samples, dtype=self._np.float32)
        result = self._mlx_whisper.transcribe(audio_arr, path_or_hf_repo=self.model_repo)
        text = str(result.get("text", "")).strip()
        lang = str(result.get("language", "") or detect_script_lang(text))
        return RecognitionResult(text=text, lang=lang, confidence=0.92, is_final=True)


class WhisperCppBridgeBackend(ASRBackend):
    """Bridges utterance PCM16 buffers to an existing whisper.cpp HTTP server (/inference)."""

    name = "whisper.cpp"

    def __init__(self, server_url: str = "http://127.0.0.1:8080/inference", timeout_sec: float = 10.0) -> None:
        self.server_url = server_url
        self.timeout_sec = timeout_sec

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        wav_bytes = wrap_pcm16_as_wav(pcm, sample_rate=sample_rate, channels=1)
        body, content_type = encode_multipart_wav(wav_bytes, {"response_format": "json"})
        req = urllib.request.Request(
            self.server_url,
            data=body,
            headers={"Content-Type": content_type},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
            raw = resp.read().decode("utf-8")
        data = json.loads(raw)
        text = str(data.get("text", "")).strip()
        lang = str(data.get("language", data.get("lang", "")) or detect_script_lang(text))
        return RecognitionResult(text=text, lang=lang, confidence=0.91, is_final=True)


def detect_script_lang(text: str) -> str:
    has_han = False
    has_kana = False
    has_hangul = False
    for ch in text:
        code = ord(ch)
        if 0x3040 <= code <= 0x30FF or 0x31F0 <= code <= 0x31FF:
            has_kana = True
        elif 0xAC00 <= code <= 0xD7AF:
            has_hangul = True
        elif 0x4E00 <= code <= 0x9FFF:
            has_han = True
    if has_kana:
        return "ja"
    if has_hangul:
        return "ko"
    if has_han:
        return "zh"
    return "en"


class LocalASRProcessor:
    """Combines per-stream Silero/TEN VAD utterance buffering, ThreadPoolExecutor inference,
    ASRBackend recognition, and unified 192-dim CAM++ OnlineSpeakerDiarizer."""

    def __init__(
        self,
        backend: ASRBackend,
        diarizer: OnlineSpeakerDiarizer,
        vad_model: str = "",
        max_workers: int = 2,
        silence_hangover_ms: int = 420,
        partial_interval_ms: int = 600,
    ) -> None:
        self.backend = backend
        self.diarizer = diarizer
        self.vad_model = vad_model
        self.silence_hangover_ms = silence_hangover_ms
        self.partial_interval_ms = partial_interval_ms
        self.executor = concurrent.futures.ThreadPoolExecutor(
            max_workers=max(1, max_workers),
            thread_name_prefix="holovoice-asr",
        )
        self._infer_lock = threading.Lock()
        self._streams_lock = threading.Lock()
        self._streams: Dict[str, VadUtteranceBuffer] = {}
        _, self._vad_kind = build_sherpa_vad(vad_model, sample_rate=16000)

    def shutdown(self) -> None:
        self.executor.shutdown(wait=False)

    def health(self) -> Dict[str, Any]:
        return {
            "ok": True,
            "backend": self.backend.name,
            "vad_model": self._vad_kind,
            "neural_speaker_embedder": self.diarizer.embedder.neural_active,
            "embedding_dim": CAMPLUSPLUS_DIM,
        }

    def handle_embed(self, payload: Dict[str, Any]) -> Tuple[int, Dict[str, Any]]:
        """Extract a unified 192-dim CAM++ embedding from real non-silent PCM16 audio."""
        pcm_b64 = str(payload.get("pcm_b64", "") or "").strip()
        if not pcm_b64:
            return 400, {"ok": False, "error": "pcm_b64 is required for 192-dim CAM++ embedding"}
        try:
            pcm = base64.b64decode(pcm_b64)
        except Exception as exc:
            return 400, {"ok": False, "error": f"invalid base64 pcm_b64: {exc}"}
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        try:
            with self._infer_lock:
                emb = self.diarizer.extract_embedding_from_pcm(pcm, sample_rate=sample_rate)
            return 200, {"ok": True, "embedding": emb, "embedding_dim": len(emb)}
        except ValueError as exc:
            return 400, {"ok": False, "error": str(exc)}
        except RuntimeError as exc:
            return 503, {"ok": False, "error": str(exc)}

    def handle_enroll(self, payload: Dict[str, Any]) -> Tuple[int, Dict[str, Any]]:
        pcm_b64 = str(payload.get("pcm_b64", "") or "").strip()
        pcm = base64.b64decode(pcm_b64) if pcm_b64 else b""
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        speaker_id = str(payload.get("speaker_id", "me") or "me")
        name = str(payload.get("name", "Me") or "Me")
        is_self = bool(payload.get("is_self", speaker_id == "me"))
        embedding = payload.get("embedding")
        try:
            with self._infer_lock:
                prof = self.diarizer.enroll(
                    speaker_id=speaker_id,
                    name=name,
                    is_self=is_self,
                    pcm=pcm,
                    sample_rate=sample_rate,
                    embedding=embedding,
                )
        except ValueError as exc:
            return 400, {"ok": False, "error": str(exc)}
        except RuntimeError as exc:
            return 503, {"ok": False, "error": str(exc)}
        return 200, {
            "ok": True,
            "speaker_id": prof.speaker_id,
            "speaker_name": prof.name,
            "is_self": prof.is_self,
            "embedding": prof.centroid,
            "embedding_dim": len(prof.centroid),
        }

    def _get_stream_buffer(self, stream_key: str, sample_rate: int) -> VadUtteranceBuffer:
        with self._streams_lock:
            buf = self._streams.get(stream_key)
            if buf is None:
                buf = VadUtteranceBuffer(
                    vad_model=self.vad_model,
                    sample_rate=sample_rate,
                    silence_hangover_ms=self.silence_hangover_ms,
                    partial_interval_ms=self.partial_interval_ms,
                )
                self._streams[stream_key] = buf
            return buf

    def handle_stream_chunk(self, payload: Dict[str, Any]) -> List[Dict[str, Any]]:
        """Process a streaming WS/UNIX audio.chunk through per-stream VAD utterance buffering."""
        pcm_b64 = str(payload.get("pcm_b64", "") or "").strip()
        pcm = base64.b64decode(pcm_b64) if pcm_b64 else b""
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        channel_hint = str(payload.get("channel_hint", "") or "")
        source_role = str(payload.get("source_role", "") or "")
        speaker_hint = str(payload.get("speaker_id", "") or "")
        speaker_name = str(payload.get("speaker_name", "") or "")
        stream_id = str(payload.get("stream_id", "") or "default")
        stream_key = f"{stream_id}:{channel_hint}:{source_role}"
        now_ms = int(payload.get("timestamp_ms") or time.time() * 1000)

        buf = self._get_stream_buffer(stream_key, sample_rate)
        utterances = buf.accept_pcm(pcm, now_ms=now_ms)
        return self._recognize_utterances(
            utterances,
            sample_rate=sample_rate,
            channel_hint=channel_hint,
            source_role=source_role,
            speaker_hint=speaker_hint,
            speaker_name=speaker_name,
        )

    def handle_stream_flush(self, payload: Dict[str, Any]) -> List[Dict[str, Any]]:
        """Force-flush buffered speech on explicit audio.commit / flush."""
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        channel_hint = str(payload.get("channel_hint", "") or "")
        source_role = str(payload.get("source_role", "") or "")
        speaker_hint = str(payload.get("speaker_id", "") or "")
        speaker_name = str(payload.get("speaker_name", "") or "")
        stream_id = str(payload.get("stream_id", "") or "default")
        stream_key = f"{stream_id}:{channel_hint}:{source_role}"
        now_ms = int(payload.get("timestamp_ms") or time.time() * 1000)

        with self._streams_lock:
            buf = self._streams.get(stream_key)
        if buf is None:
            return []
        utterances = buf.flush(now_ms=now_ms)
        return self._recognize_utterances(
            utterances,
            sample_rate=sample_rate,
            channel_hint=channel_hint,
            source_role=source_role,
            speaker_hint=speaker_hint,
            speaker_name=speaker_name,
        )

    def handle_http_transcribe(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        """Transcribe a complete utterance submitted to POST /v1/transcribe."""
        pcm_b64 = str(payload.get("pcm_b64", "") or "").strip()
        pcm = base64.b64decode(pcm_b64) if pcm_b64 else b""
        if not pcm:
            return {"text": "", "is_final": True}
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        channel_hint = str(payload.get("channel_hint", "") or "")
        source_role = str(payload.get("source_role", "") or "")
        speaker_hint = str(payload.get("speaker_id", "") or "")
        speaker_name = str(payload.get("speaker_name", "") or "")
        now_ms = int(time.time() * 1000)
        dur_ms = int((len(pcm) // 2) * 1000 / max(sample_rate, 1))
        utt = BufferedUtterance(
            utterance_id=f"http-{uuid.uuid4().hex[:8]}",
            pcm=pcm,
            is_final=True,
            start_ms=now_ms - dur_ms,
            end_ms=now_ms,
            duration_ms=dur_ms,
        )
        results = self._recognize_utterances(
            [utt],
            sample_rate=sample_rate,
            channel_hint=channel_hint,
            source_role=source_role,
            speaker_hint=speaker_hint,
            speaker_name=speaker_name,
        )
        return results[0] if results else {"text": "", "is_final": True}

    def _recognize_utterances(
        self,
        utterances: Sequence[BufferedUtterance],
        sample_rate: int,
        channel_hint: str,
        source_role: str,
        speaker_hint: str,
        speaker_name: str,
    ) -> List[Dict[str, Any]]:
        outputs: List[Dict[str, Any]] = []
        for utt in utterances:
            with self._infer_lock:
                rec = self.backend.transcribe(utt.pcm, sample_rate=sample_rate)
                if not rec.text:
                    continue
                decision = self.diarizer.assign(
                    pcm=utt.pcm,
                    sample_rate=sample_rate,
                    channel_hint=channel_hint,
                    source_role=source_role,
                    speaker_hint=speaker_hint,
                    speaker_name=speaker_name,
                    timestamp_ms=utt.end_ms,
                )
            outputs.append(
                {
                    "utterance_id": utt.utterance_id,
                    "text": rec.text,
                    "lang": rec.lang,
                    "emotion": rec.emotion,
                    "events": rec.events,
                    "is_final": utt.is_final,
                    "confidence": round(min(rec.confidence, decision.confidence), 2),
                    "speaker_id": decision.speaker_id,
                    "speaker_name": decision.speaker_name,
                    "is_self": decision.is_self,
                    "energy_db": decision.energy_db,
                    "embedding": decision.embedding,
                    "channel_hint": channel_hint,
                    "source_role": source_role,
                    "duration_ms": utt.duration_ms,
                    "start_ms": utt.start_ms,
                    "end_ms": utt.end_ms,
                }
            )
        return outputs


def make_http_server(host: str, port: int, processor: LocalASRProcessor) -> ThreadingHTTPServer:
    """Create a threaded HTTP server exposing /health, /v1/transcribe, /v1/embed, and /v1/enroll."""

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            return

        def _send_json(self, code: int, body: Dict[str, Any]) -> None:
            raw = json.dumps(body).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:  # noqa: N802
            if self.path == "/health":
                self._send_json(200, processor.health())
                return
            self._send_json(404, {"ok": False, "error": "not found"})

        def do_POST(self) -> None:  # noqa: N802
            length = int(self.headers.get("Content-Length", "0") or "0")
            raw = self.rfile.read(min(length, 16 * 1024 * 1024))
            try:
                payload = json.loads(raw.decode("utf-8")) if raw else {}
            except json.JSONDecodeError as exc:
                self._send_json(400, {"ok": False, "error": f"invalid json: {exc}"})
                return

            if self.path == "/v1/transcribe":
                self._send_json(200, processor.handle_http_transcribe(payload))
                return
            if self.path == "/v1/embed":
                code, body = processor.handle_embed(payload)
                self._send_json(code, body)
                return
            if self.path == "/v1/enroll":
                code, body = processor.handle_enroll(payload)
                self._send_json(code, body)
                return
            self._send_json(404, {"ok": False, "error": "not found"})

    return ThreadingHTTPServer((host, port), Handler)


class ThreadingUnixStreamServer(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
    daemon_threads = True


def make_unix_server(socket_path: str, processor: LocalASRProcessor) -> ThreadingUnixStreamServer:
    """Create a UNIX domain socket NDJSON server matching Go LocalProvider unix:// transport."""
    if os.path.exists(socket_path):
        os.unlink(socket_path)

    class UnixHandler(socketserver.StreamRequestHandler):
        def handle(self) -> None:
            for line in self.rfile:
                line = line.strip()
                if not line:
                    continue
                try:
                    msg = json.loads(line.decode("utf-8"))
                except json.JSONDecodeError:
                    continue
                msg_type = msg.get("type", "audio.chunk")
                if msg_type == "embed":
                    _, resp = processor.handle_embed(msg)
                    self.wfile.write((json.dumps(resp) + "\n").encode("utf-8"))
                    self.wfile.flush()
                elif msg_type == "enroll":
                    _, resp = processor.handle_enroll(msg)
                    self.wfile.write((json.dumps(resp) + "\n").encode("utf-8"))
                    self.wfile.flush()
                elif msg_type in ("audio.commit", "flush"):
                    for resp in processor.handle_stream_flush(msg):
                        self.wfile.write((json.dumps(resp) + "\n").encode("utf-8"))
                    self.wfile.flush()
                else:
                    for resp in processor.handle_stream_chunk(msg):
                        self.wfile.write((json.dumps(resp) + "\n").encode("utf-8"))
                    self.wfile.flush()

    return ThreadingUnixStreamServer(socket_path, UnixHandler)


async def run_ws_server(host: str, port: int, processor: LocalASRProcessor) -> None:
    """Run WebSocket server on ws://<host>:<port>/ws/asr offloading all inference to ThreadPoolExecutor."""
    import websockets  # type: ignore

    loop = asyncio.get_running_loop()

    async def ws_handler(websocket: Any) -> None:
        conn_id = f"ws-{uuid.uuid4().hex[:8]}"
        try:
            async for raw in websocket:
                if isinstance(raw, bytes):
                    payload: Dict[str, Any] = {
                        "type": "audio.chunk",
                        "pcm_b64": base64.b64encode(raw).decode("ascii"),
                        "sample_rate_hz": 16000,
                        "stream_id": conn_id,
                    }
                else:
                    payload = json.loads(raw)
                    payload.setdefault("stream_id", conn_id)

                msg_type = payload.get("type", "audio.chunk")
                if msg_type == "embed":
                    _, resp = await loop.run_in_executor(processor.executor, processor.handle_embed, payload)
                    await websocket.send(json.dumps(resp))
                elif msg_type == "enroll":
                    _, resp = await loop.run_in_executor(processor.executor, processor.handle_enroll, payload)
                    await websocket.send(json.dumps(resp))
                elif msg_type in ("audio.commit", "flush"):
                    events = await loop.run_in_executor(processor.executor, processor.handle_stream_flush, payload)
                    for ev in events:
                        await websocket.send(json.dumps(ev))
                else:
                    events = await loop.run_in_executor(processor.executor, processor.handle_stream_chunk, payload)
                    for ev in events:
                        await websocket.send(json.dumps(ev))
        finally:
            await loop.run_in_executor(
                processor.executor,
                processor.handle_stream_flush,
                {"stream_id": conn_id},
            )

    async with websockets.serve(ws_handler, host, port):
        await asyncio.Future()


def build_backend(args: argparse.Namespace, discovered: Dict[str, str]) -> ASRBackend:
    choice = args.backend
    if choice == "auto":
        # Prefer sherpa-onnx if installed + models present -> mlx-whisper -> faster-whisper -> whispercpp.
        if _module_available("sherpa_onnx") and (
            args.sensevoice_model
            or args.paraformer_model
            or discovered.get("sensevoice_model")
            or discovered.get("zipformer_encoder")
        ):
            choice = "sherpa"
        elif _module_available("mlx_whisper"):
            choice = "mlx-whisper"
        elif _module_available("faster_whisper"):
            choice = "faster-whisper"
        elif args.whispercpp_url or os.environ.get("WHISPERCPP_URL"):
            choice = "whispercpp"
        else:
            raise RuntimeError(
                "No real local ASR backend ready! Install sherpa-onnx (`pip install sherpa-onnx websockets`) "
                "with models in ~/.cache/holovoice-models/, OR install `mlx-whisper` / `faster-whisper`, "
                "OR pass `--backend whispercpp --whispercpp-url http://127.0.0.1:8080/inference`."
            )

    if choice == "sherpa":
        return SherpaOnnxBackend(
            tokens=args.tokens or discovered.get("tokens", ""),
            sensevoice_model=args.sensevoice_model or discovered.get("sensevoice_model", ""),
            paraformer_model=args.paraformer_model,
            zipformer_encoder=discovered.get("zipformer_encoder", ""),
            zipformer_decoder=discovered.get("zipformer_decoder", ""),
            zipformer_joiner=discovered.get("zipformer_joiner", ""),
            zipformer_tokens=discovered.get("zipformer_tokens", ""),
            num_threads=args.threads,
        )
    if choice == "mlx-whisper":
        return MlxWhisperBackend(model_repo=args.mlx_model)
    if choice == "faster-whisper":
        return FasterWhisperBackend(model_size=args.whisper_model)
    if choice == "whispercpp":
        return WhisperCppBridgeBackend(server_url=args.whispercpp_url or "http://127.0.0.1:8080/inference")
    raise ValueError(f"unsupported backend: {choice}")


def _module_available(name: str) -> bool:
    import importlib.util

    return importlib.util.find_spec(name) is not None


def main() -> None:
    parser = argparse.ArgumentParser(description="HoloVoice XR local production ASR & CAM++ diarization worker")
    parser.add_argument(
        "--backend",
        choices=["auto", "sherpa", "faster-whisper", "mlx-whisper", "whispercpp"],
        default="auto",
        help="Real ASR backend (default: auto-detect installed sherpa-onnx / mlx-whisper / faster-whisper)",
    )
    parser.add_argument("--model-dir", default=DEFAULT_MODEL_DIR, help="Directory with offline ONNX models")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--http-port", type=int, default=9489)
    parser.add_argument("--ws-port", type=int, default=9490, help="WebSocket port (0 to disable)")
    parser.add_argument("--unix-socket", default="", help="Optional UNIX domain socket path for NDJSON streaming")
    parser.add_argument("--sensevoice-model", default="")
    parser.add_argument("--paraformer-model", default="")
    parser.add_argument("--tokens", default="")
    parser.add_argument("--vad-model", default="", help="Path to ten-vad.onnx or silero_vad_v5.onnx")
    parser.add_argument("--speaker-model", default="", help="Path to 192-dim 3D-Speaker CAM++ ONNX model")
    parser.add_argument("--whisper-model", default="small")
    parser.add_argument("--mlx-model", default="mlx-community/whisper-large-v3-turbo")
    parser.add_argument("--whispercpp-url", default="")
    parser.add_argument("--threads", type=int, default=2)
    parser.add_argument("--workers", type=int, default=2, help="ThreadPoolExecutor worker count")
    args = parser.parse_args()

    discovered = discover_local_models(args.model_dir)
    vad_model = args.vad_model or discovered.get("vad_model", "")
    speaker_model = args.speaker_model or discovered.get("speaker_model", "")

    embedder = SherpaSpeakerEmbedder(model_path=speaker_model, model_dir=args.model_dir, num_threads=args.threads)
    diarizer = OnlineSpeakerDiarizer(embedder=embedder)
    backend = build_backend(args, discovered)
    processor = LocalASRProcessor(
        backend=backend,
        diarizer=diarizer,
        vad_model=vad_model,
        max_workers=args.workers,
    )

    http_srv = make_http_server(args.host, args.http_port, processor)
    http_thread = threading.Thread(target=http_srv.serve_forever, daemon=True)
    http_thread.start()
    print(
        f"[local_asr] HTTP ready at http://{args.host}:{args.http_port} "
        f"(backend={backend.name}, vad={processor.health()['vad_model']}, campp_192={embedder.neural_active})",
        flush=True,
    )

    unix_srv = None
    if args.unix_socket:
        unix_srv = make_unix_server(args.unix_socket, processor)
        threading.Thread(target=unix_srv.serve_forever, daemon=True).start()
        print(f"[local_asr] UNIX socket ready at unix://{args.unix_socket}", flush=True)

    try:
        if args.ws_port > 0:
            print(f"[local_asr] WebSocket ready at ws://{args.host}:{args.ws_port}/ws/asr", flush=True)
            asyncio.run(run_ws_server(args.host, args.ws_port, processor))
        else:
            while True:
                time.sleep(1.0)
    except KeyboardInterrupt:
        pass
    finally:
        processor.shutdown()
        http_srv.shutdown()
        if unix_srv is not None:
            unix_srv.shutdown()
            if args.unix_socket and os.path.exists(args.unix_socket):
                os.unlink(args.unix_socket)


if __name__ == "__main__":
    main()
