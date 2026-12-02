#!/usr/bin/env python3
"""HoloVoice XR local open-source ASR & speaker diarization worker.

Integrates:
  - sherpa-onnx (SenseVoiceSmall / Paraformer + Silero VAD v5 + 3D-Speaker CAM++ / WeSpeaker)
  - faster-whisper (optional local CTranslate2 backend)
  - whisper.cpp HTTP server bridge (/inference multipart WAV)
  - mock backend for zero-download smoke testing

Transports exposed for Go holovoice-daemon (--provider local):
  - HTTP: GET /health, POST /v1/transcribe, POST /v1/enroll
  - WebSocket: ws://127.0.0.1:<ws-port>/ws/asr
  - UNIX Domain Socket: --unix-socket /tmp/holovoice-local-asr.sock (NDJSON streaming)
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import io
import json
import os
import socket
import socketserver
import struct
import threading
import time
import urllib.request
import uuid
import wave
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, Optional, Tuple

from diarizer import (
    OnlineSpeakerDiarizer,
    SherpaSpeakerEmbedder,
    compute_energy_db,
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


@dataclass
class RecognitionResult:
    text: str
    lang: str = "en"
    emotion: str = ""
    confidence: float = 0.90
    is_final: bool = True


class ASRBackend:
    """Base interface for local ASR backends."""

    name: str = "base"

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        raise NotImplementedError


class MockEnergyBackend(ASRBackend):
    """Zero-dependency energy-triggered backend for offline smoke tests."""

    name = "mock"

    def __init__(self, speech_threshold_db: float = -45.0) -> None:
        self.speech_threshold_db = speech_threshold_db
        self._counter = 0

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        samples = pcm16_to_floats(pcm)
        db = compute_energy_db(samples)
        if db < self.speech_threshold_db:
            return RecognitionResult(text="", lang="en", is_final=True, confidence=0.0)
        self._counter += 1
        dur_ms = int(len(samples) * 1000 / max(sample_rate, 1))
        return RecognitionResult(
            text=f"Local ASR segment #{self._counter} ({dur_ms}ms)",
            lang="en",
            emotion="neutral",
            confidence=0.92,
            is_final=True,
        )


class SherpaOnnxBackend(ASRBackend):
    """sherpa-onnx backend supporting SenseVoiceSmall / Paraformer + optional Silero VAD v5."""

    name = "sherpa-onnx"

    def __init__(
        self,
        tokens: str,
        sensevoice_model: str = "",
        paraformer_model: str = "",
        vad_model: str = "",
        num_threads: int = 2,
        provider: str = "cpu",
    ) -> None:
        import sherpa_onnx  # type: ignore

        if sensevoice_model:
            self._recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
                model=sensevoice_model,
                tokens=tokens,
                num_threads=num_threads,
                use_itn=True,
                provider=provider,
            )
        elif paraformer_model:
            self._recognizer = sherpa_onnx.OfflineRecognizer.from_paraformer(
                paraformer=paraformer_model,
                tokens=tokens,
                num_threads=num_threads,
                provider=provider,
            )
        else:
            raise ValueError("Provide --sensevoice-model or --paraformer-model for sherpa backend")

        self._vad = None
        if vad_model:
            vad_cfg = sherpa_onnx.VadModelConfig()
            vad_cfg.silero_vad.model = vad_model
            vad_cfg.silero_vad.threshold = 0.5
            vad_cfg.silero_vad.min_silence_duration = 0.35
            vad_cfg.silero_vad.min_speech_duration = 0.25
            vad_cfg.sample_rate = 16000
            self._vad = sherpa_onnx.VoiceActivityDetector(vad_cfg, buffer_size_in_seconds=30)

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        samples = pcm16_to_floats(pcm)
        if not samples:
            return RecognitionResult(text="")

        speech = samples
        if self._vad is not None:
            self._vad.accept_waveform(samples)
            segments = []
            while not self._vad.empty():
                segments.extend(self._vad.front.samples)
                self._vad.pop()
            if segments:
                speech = segments

        stream = self._recognizer.create_stream()
        stream.accept_waveform(sample_rate, speech)
        self._recognizer.decode_stream(stream)
        res = stream.result
        lang = getattr(res, "lang", "") or "zh"
        emotion = getattr(res, "emotion", "") or ""
        return RecognitionResult(
            text=(res.text or "").strip(),
            lang=lang.lstrip("<|").rstrip("|>").lower() or "zh",
            emotion=emotion.lstrip("<|").rstrip("|>").lower(),
            confidence=0.93,
            is_final=True,
        )


class FasterWhisperBackend(ASRBackend):
    """Optional faster-whisper (CTranslate2) local ASR backend."""

    name = "faster-whisper"

    def __init__(self, model_size: str = "small", device: str = "auto", compute_type: str = "int8") -> None:
        from faster_whisper import WhisperModel  # type: ignore

        self._model = WhisperModel(model_size, device=device, compute_type=compute_type)

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        wav_bytes = wrap_pcm16_as_wav(pcm, sample_rate=sample_rate, channels=1)
        segments, info = self._model.transcribe(io.BytesIO(wav_bytes), vad_filter=True)
        text = " ".join(seg.text.strip() for seg in segments if seg.text.strip()).strip()
        lang = getattr(info, "language", "en") or "en"
        prob = float(getattr(info, "language_probability", 0.90) or 0.90)
        return RecognitionResult(text=text, lang=lang, confidence=round(prob, 2), is_final=True)


class WhisperCppBridgeBackend(ASRBackend):
    """Bridges PCM16 chunks to an existing whisper.cpp HTTP server (/inference)."""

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
        lang = str(data.get("language", data.get("lang", "en")) or "en")
        return RecognitionResult(text=text, lang=lang, confidence=0.91, is_final=True)


class LocalASRProcessor:
    """Combines an ASRBackend and OnlineSpeakerDiarizer into one thread-safe inference pipeline."""

    def __init__(self, backend: ASRBackend, diarizer: OnlineSpeakerDiarizer) -> None:
        self.backend = backend
        self.diarizer = diarizer
        self._lock = threading.Lock()
        self._utt_seq = 0

    def health(self) -> Dict[str, Any]:
        return {
            "ok": True,
            "backend": self.backend.name,
            "neural_speaker_embedder": self.diarizer.embedder.neural_active,
        }

    def handle_enroll(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        pcm = base64.b64decode(payload["pcm_b64"]) if payload.get("pcm_b64") else b""
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        speaker_id = str(payload.get("speaker_id", "me") or "me")
        name = str(payload.get("name", "Me") or "Me")
        is_self = bool(payload.get("is_self", speaker_id == "me"))
        embedding = payload.get("embedding")
        with self._lock:
            prof = self.diarizer.enroll(
                speaker_id=speaker_id,
                name=name,
                is_self=is_self,
                pcm=pcm,
                sample_rate=sample_rate,
                embedding=embedding,
            )
        return {
            "ok": True,
            "speaker_id": prof.speaker_id,
            "speaker_name": prof.name,
            "is_self": prof.is_self,
            "embedding": prof.centroid,
        }

    def handle_audio(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        pcm_b64 = payload.get("pcm_b64", "")
        pcm = base64.b64decode(pcm_b64) if pcm_b64 else b""
        sample_rate = int(payload.get("sample_rate_hz", 16000) or 16000)
        channel_hint = str(payload.get("channel_hint", "") or "")
        now_ms = int(time.time() * 1000)

        with self._lock:
            rec = self.backend.transcribe(pcm, sample_rate=sample_rate)
            if not rec.text:
                return {"text": "", "is_final": True}
            decision = self.diarizer.assign(
                pcm=pcm,
                sample_rate=sample_rate,
                channel_hint=channel_hint,
                timestamp_ms=now_ms,
            )
            self._utt_seq += 1
            utt_id = f"local-{self._utt_seq}"

        return {
            "utterance_id": utt_id,
            "text": rec.text,
            "lang": rec.lang,
            "emotion": rec.emotion,
            "is_final": rec.is_final,
            "confidence": round(min(rec.confidence, decision.confidence), 2),
            "speaker_id": decision.speaker_id,
            "speaker_name": decision.speaker_name,
            "is_self": decision.is_self,
            "energy_db": decision.energy_db,
            "embedding": decision.embedding,
            "start_ms": now_ms,
            "end_ms": now_ms,
        }


def make_http_server(host: str, port: int, processor: LocalASRProcessor) -> ThreadingHTTPServer:
    """Create a threaded HTTP server exposing /health, /v1/transcribe, and /v1/enroll."""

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
            raw = self.rfile.read(min(length, 8 * 1024 * 1024))
            try:
                payload = json.loads(raw.decode("utf-8")) if raw else {}
            except json.JSONDecodeError as exc:
                self._send_json(400, {"ok": False, "error": f"invalid json: {exc}"})
                return

            if self.path == "/v1/transcribe":
                self._send_json(200, processor.handle_audio(payload))
                return
            if self.path == "/v1/enroll":
                self._send_json(200, processor.handle_enroll(payload))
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
                if msg_type == "enroll":
                    resp = processor.handle_enroll(msg)
                else:
                    resp = processor.handle_audio(msg)
                if resp.get("text") or resp.get("ok"):
                    self.wfile.write((json.dumps(resp) + "\n").encode("utf-8"))
                    self.wfile.flush()

    return ThreadingUnixStreamServer(socket_path, UnixHandler)


async def run_ws_server(host: str, port: int, processor: LocalASRProcessor) -> None:
    """Run WebSocket server on ws://<host>:<port>/ws/asr using websockets package if installed."""
    import websockets  # type: ignore

    async def ws_handler(websocket: Any) -> None:
        async for raw in websocket:
            if isinstance(raw, bytes):
                payload = {"pcm_b64": base64.b64encode(raw).decode("ascii"), "sample_rate_hz": 16000}
            else:
                payload = json.loads(raw)
            msg_type = payload.get("type", "audio.chunk")
            if msg_type == "enroll":
                resp = processor.handle_enroll(payload)
            else:
                resp = processor.handle_audio(payload)
            if resp.get("text") or resp.get("ok"):
                await websocket.send(json.dumps(resp))

    async with websockets.serve(ws_handler, host, port):
        await asyncio.Future()


def build_backend(args: argparse.Namespace) -> ASRBackend:
    if args.backend == "sherpa":
        return SherpaOnnxBackend(
            tokens=args.tokens,
            sensevoice_model=args.sensevoice_model,
            paraformer_model=args.paraformer_model,
            vad_model=args.vad_model,
            num_threads=args.threads,
        )
    if args.backend == "faster-whisper":
        return FasterWhisperBackend(model_size=args.whisper_model)
    if args.backend == "whispercpp":
        return WhisperCppBridgeBackend(server_url=args.whispercpp_url)
    return MockEnergyBackend()


def main() -> None:
    parser = argparse.ArgumentParser(description="HoloVoice XR local ASR & diarization worker")
    parser.add_argument("--backend", choices=["mock", "sherpa", "faster-whisper", "whispercpp"], default="mock")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--http-port", type=int, default=9489)
    parser.add_argument("--ws-port", type=int, default=0, help="Optional WebSocket port (requires websockets package)")
    parser.add_argument("--unix-socket", default="", help="Optional UNIX domain socket path for NDJSON streaming")
    parser.add_argument("--sensevoice-model", default="")
    parser.add_argument("--paraformer-model", default="")
    parser.add_argument("--tokens", default="")
    parser.add_argument("--vad-model", default="")
    parser.add_argument("--speaker-model", default="", help="3D-Speaker CAM++ or WeSpeaker ONNX model")
    parser.add_argument("--whisper-model", default="small")
    parser.add_argument("--whispercpp-url", default="http://127.0.0.1:8080/inference")
    parser.add_argument("--threads", type=int, default=2)
    args = parser.parse_args()

    embedder = SherpaSpeakerEmbedder(model_path=args.speaker_model, num_threads=args.threads)
    diarizer = OnlineSpeakerDiarizer(embedder=embedder)
    backend = build_backend(args)
    processor = LocalASRProcessor(backend=backend, diarizer=diarizer)

    http_srv = make_http_server(args.host, args.http_port, processor)
    http_thread = threading.Thread(target=http_srv.serve_forever, daemon=True)
    http_thread.start()
    print(f"[local_asr] HTTP ready at http://{args.host}:{args.http_port} (backend={backend.name})", flush=True)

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
        http_srv.shutdown()
        if unix_srv is not None:
            unix_srv.shutdown()
            if args.unix_socket and os.path.exists(args.unix_socket):
                os.unlink(args.unix_socket)


if __name__ == "__main__":
    main()
