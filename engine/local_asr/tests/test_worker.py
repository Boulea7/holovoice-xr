"""Unit & local-transport integration tests for engine/local_asr (unified 192-dim CAM++ & VAD utterance buffering)."""

from __future__ import annotations

import base64
import json
import math
import os
import socket
import struct
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import List, Sequence

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from diarizer import (  # noqa: E402
    CAMPLUSPLUS_DIM,
    OnlineSpeakerDiarizer,
    cosine_similarity,
    split_stereo_pcm16,
    validate_campp_embedding,
)
from worker import (  # noqa: E402
    ASRBackend,
    LocalASRProcessor,
    RecognitionResult,
    VadUtteranceBuffer,
    WhisperCppBridgeBackend,
    extract_embedded_event_tags,
    make_http_server,
    make_unix_server,
    normalize_event_id,
    normalize_event_ids,
    wrap_pcm16_as_wav,
)


def make_sine_pcm16(freq_hz: float, duration_sec: float = 0.6, amp: float = 0.5, sample_rate: int = 16000) -> bytes:
    n = int(sample_rate * duration_sec)
    samples = [
        int(max(-32767, min(32767, amp * 32767.0 * math.sin(2.0 * math.pi * freq_hz * i / sample_rate))))
        for i in range(n)
    ]
    return struct.pack(f"<{n}h", *samples)


def make_silence_pcm16(duration_sec: float = 0.5, sample_rate: int = 16000) -> bytes:
    return b"\x00\x00" * int(sample_rate * duration_sec)


def unit_192(axis: int) -> List[float]:
    v = [0.0] * CAMPLUSPLUS_DIM
    v[axis % CAMPLUSPLUS_DIM] = 1.0
    return v


class StubCAMPlusPlusEmbedder:
    """Deterministic 192-dim test stub (strictly inside tests; never used in production worker)."""

    embedding_dim = CAMPLUSPLUS_DIM

    def __init__(self) -> None:
        self.calls = 0

    @property
    def neural_active(self) -> bool:
        return True

    def extract(self, samples: Sequence[float], sample_rate: int = 16000) -> List[float]:
        self.calls += 1
        # Distinguish low-freq vs high-freq test tones via zero-crossing rate into orthogonal 192-dim vectors.
        zc = sum(
            1
            for i in range(1, len(samples))
            if (samples[i - 1] >= 0 and samples[i] < 0) or (samples[i - 1] < 0 and samples[i] >= 0)
        )
        zcr = zc / max(len(samples), 1)
        return unit_192(0 if zcr < 0.08 else 1)

    def extract_optional(self, samples: Sequence[float], sample_rate: int = 16000) -> List[float]:
        return self.extract(samples, sample_rate=sample_rate)


class StubASRBackend(ASRBackend):
    name = "stub-test"

    def __init__(self) -> None:
        self.received_durations_ms: List[int] = []

    def transcribe(self, pcm: bytes, sample_rate: int = 16000) -> RecognitionResult:
        dur_ms = int((len(pcm) // 2) * 1000 / max(sample_rate, 1))
        self.received_durations_ms.append(dur_ms)
        return RecognitionResult(
            text=f"Recognized utterance ({dur_ms}ms)",
            lang="en",
            emotion="neutral",
            confidence=0.95,
            is_final=True,
        )


class TestUnified192DimDiarizer(unittest.TestCase):
    def test_enroll_rejects_empty_silent_and_wrong_dim(self) -> None:
        diarizer = OnlineSpeakerDiarizer(embedder=StubCAMPlusPlusEmbedder())  # type: ignore[arg-type]

        with self.assertRaises(ValueError):
            diarizer.enroll(speaker_id="me", pcm=b"")

        with self.assertRaises(ValueError):
            diarizer.enroll(speaker_id="me", pcm=make_silence_pcm16(1.0))

        with self.assertRaises(ValueError):
            diarizer.enroll(speaker_id="me", embedding=[1.0] * 32)

    def test_enroll_cluster_and_interlocutor_mic_guard(self) -> None:
        diarizer = OnlineSpeakerDiarizer(embedder=StubCAMPlusPlusEmbedder(), similarity_threshold=0.52)  # type: ignore[arg-type]
        me_pcm = make_sine_pcm16(180.0, duration_sec=1.1, amp=0.6)
        other_pcm = make_sine_pcm16(1650.0, duration_sec=1.1, amp=0.25)

        prof = diarizer.enroll(speaker_id="me", name="Me", is_self=True, pcm=me_pcm)
        self.assertEqual(len(prof.centroid), CAMPLUSPLUS_DIM)

        d_me = diarizer.assign(me_pcm, timestamp_ms=1000)
        self.assertEqual(d_me.speaker_id, "me")
        self.assertTrue(d_me.is_self)
        self.assertEqual(len(d_me.embedding), CAMPLUSPLUS_DIM)

        d_other = diarizer.assign(other_pcm, timestamp_ms=2000)
        self.assertNotEqual(d_other.speaker_id, "me")
        self.assertFalse(d_other.is_self)

        # Phone Companion interlocutor_mic NEVER assigns to "me" even with identical voice & loud energy!
        d_phone = diarizer.assign(me_pcm, source_role="interlocutor_mic", timestamp_ms=3500)
        self.assertFalse(d_phone.is_self)
        self.assertNotEqual(d_phone.speaker_id, "me")

    def test_stereo_split_and_left_channel_self_routing(self) -> None:
        left_in = make_sine_pcm16(220.0, duration_sec=0.05)
        right_in = make_sine_pcm16(880.0, duration_sec=0.05)
        interleaved = bytearray()
        for i in range(0, len(left_in), 2):
            interleaved.extend(left_in[i : i + 2])
            interleaved.extend(right_in[i : i + 2])

        left_out, right_out = split_stereo_pcm16(bytes(interleaved))
        self.assertEqual(left_out, left_in)
        self.assertEqual(right_out, right_in)

        diarizer = OnlineSpeakerDiarizer(embedder=StubCAMPlusPlusEmbedder())  # type: ignore[arg-type]
        dec = diarizer.assign(left_out, channel_hint="left", timestamp_ms=1000)
        self.assertEqual(dec.speaker_id, "me")
        self.assertTrue(dec.is_self)
        self.assertAlmostEqual(cosine_similarity(unit_192(0), validate_campp_embedding(unit_192(0))), 1.0)


class TestVadUtteranceBufferingAndTransports(unittest.TestCase):
    def test_vad_buffers_100ms_chunks_into_full_utterance(self) -> None:
        buf = VadUtteranceBuffer(silence_hangover_ms=300, partial_interval_ms=500)
        ts = 10000

        # 300ms of silence produces zero utterances.
        for _ in range(3):
            self.assertEqual(buf.accept_pcm(make_silence_pcm16(0.1), now_ms=ts), [])
            ts += 100

        # 700ms of speech in 100ms chunks produces a partial (>=500ms), NOT 7 separate 100ms calls!
        partials = []
        for _ in range(7):
            evts = buf.accept_pcm(make_sine_pcm16(260.0, duration_sec=0.1, amp=0.5), now_ms=ts)
            partials.extend(evts)
            ts += 100
        self.assertGreaterEqual(len(partials), 1)
        self.assertTrue(all(not e.is_final for e in partials))

        # 400ms of trailing silence triggers one finalized full utterance containing the buffered speech!
        finals = []
        for _ in range(4):
            evts = buf.accept_pcm(make_silence_pcm16(0.1), now_ms=ts)
            finals.extend(evts)
            ts += 100
        self.assertEqual(len(finals), 1)
        self.assertTrue(finals[0].is_final)
        self.assertGreaterEqual(finals[0].duration_ms, 700)
        self.assertEqual(finals[0].utterance_id, partials[0].utterance_id)

    def test_wav_wrapper_header(self) -> None:
        pcm = make_sine_pcm16(440.0, duration_sec=0.1)
        wav = wrap_pcm16_as_wav(pcm, sample_rate=16000, channels=1)
        self.assertEqual(wav[:4], b"RIFF")
        self.assertEqual(wav[8:12], b"WAVE")

    def test_whispercpp_http_bridge(self) -> None:
        received_content_type = []

        class MockWhisperCppHandler(BaseHTTPRequestHandler):
            def log_message(self, format, *args):  # noqa: A002
                return

            def do_POST(self):  # noqa: N802
                received_content_type.append(self.headers.get("Content-Type", ""))
                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(length)
                assert b"RIFF" in body and b"WAVE" in body
                payload = json.dumps({"text": "Spatial captions online via whisper.cpp", "language": "en"}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

        srv = ThreadingHTTPServer(("127.0.0.1", 0), MockWhisperCppHandler)
        port = srv.server_address[1]
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            backend = WhisperCppBridgeBackend(server_url=f"http://127.0.0.1:{port}/inference")
            res = backend.transcribe(make_sine_pcm16(300.0, duration_sec=0.6))
            self.assertEqual(res.text, "Spatial captions online via whisper.cpp")
            self.assertEqual(res.lang, "en")
            self.assertTrue(received_content_type[0].startswith("multipart/form-data; boundary="))
        finally:
            srv.shutdown()
            srv.server_close()

    def test_http_embed_enroll_transcribe_and_unix_vad_stream(self) -> None:
        stub_backend = StubASRBackend()
        diarizer = OnlineSpeakerDiarizer(embedder=StubCAMPlusPlusEmbedder())  # type: ignore[arg-type]
        processor = LocalASRProcessor(backend=stub_backend, diarizer=diarizer, silence_hangover_ms=300)

        http_srv = make_http_server("127.0.0.1", 0, processor)
        port = http_srv.server_address[1]
        threading.Thread(target=http_srv.serve_forever, daemon=True).start()
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/health") as r:
                health = json.loads(r.read().decode("utf-8"))
                self.assertTrue(health["ok"])
                self.assertEqual(health["embedding_dim"], CAMPLUSPLUS_DIM)

            # Empty /v1/embed must return 400.
            empty_req = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/embed",
                data=json.dumps({}).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(empty_req)
            self.assertEqual(ctx.exception.code, 400)

            # Real PCM /v1/embed returns unified 192-dim CAM++ vector.
            pcm = make_sine_pcm16(220.0, duration_sec=0.8, amp=0.5)
            embed_req = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/embed",
                data=json.dumps({"pcm_b64": base64.b64encode(pcm).decode("ascii"), "sample_rate_hz": 16000}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(embed_req) as r:
                embedded = json.loads(r.read().decode("utf-8"))
                self.assertTrue(embedded["ok"])
                self.assertEqual(len(embedded["embedding"]), CAMPLUSPLUS_DIM)

            # Enroll + transcribe via HTTP.
            enroll_req = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/enroll",
                data=json.dumps({
                    "speaker_id": "me",
                    "name": "Me",
                    "is_self": True,
                    "pcm_b64": base64.b64encode(pcm).decode("ascii"),
                }).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(enroll_req) as r:
                enrolled = json.loads(r.read().decode("utf-8"))
                self.assertTrue(enrolled["ok"])
                self.assertEqual(len(enrolled["embedding"]), CAMPLUSPLUS_DIM)

            trans_req = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/transcribe",
                data=json.dumps({"pcm_b64": base64.b64encode(pcm).decode("ascii"), "sample_rate_hz": 16000}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(trans_req) as r:
                out = json.loads(r.read().decode("utf-8"))
                self.assertEqual(out["speaker_id"], "me")
                self.assertTrue(out["is_self"])
                self.assertEqual(len(out["embedding"]), CAMPLUSPLUS_DIM)
        finally:
            http_srv.shutdown()
            http_srv.server_close()

        # UNIX domain socket streaming with VAD buffering + explicit commit flush.
        with tempfile.TemporaryDirectory() as tmpdir:
            sock_path = os.path.join(tmpdir, "local-asr.sock")
            unix_srv = make_unix_server(sock_path, processor)
            threading.Thread(target=unix_srv.serve_forever, daemon=True).start()
            try:
                client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
                client.connect(sock_path)
                chunk = make_sine_pcm16(220.0, duration_sec=0.4, amp=0.5)
                msg = json.dumps({
                    "type": "audio.chunk",
                    "stream_id": "u1",
                    "pcm_b64": base64.b64encode(chunk).decode("ascii"),
                    "sample_rate_hz": 16000,
                }) + "\n"
                flush = json.dumps({"type": "audio.commit", "stream_id": "u1", "sample_rate_hz": 16000}) + "\n"
                client.sendall((msg + flush).encode("utf-8"))
                raw_line = client.makefile("r").readline()
                client.close()
                parsed = json.loads(raw_line)
                self.assertEqual(parsed["speaker_id"], "me")
                self.assertTrue(parsed["is_final"])
                self.assertEqual(len(parsed["embedding"]), CAMPLUSPLUS_DIM)
            finally:
                unix_srv.shutdown()
                unix_srv.server_close()
        processor.shutdown()


class TestSenseVoiceEventNormalization(unittest.TestCase):
    """Contract C-T24: raw SenseVoice event tags become the stable wire ids."""

    def test_normalize_single_event_tokens(self) -> None:
        cases = {
            "laughter": "laughter",
            "LAUGHTER": "laughter",
            "<|Laughter|>": "laughter",
            "<|Applause|>": "applause",
            "applause": "applause",
            "<|BGM|>": "music",
            "bgm": "music",
            "music": "music",
            "cough": "cough",
            "cry": "cry",
            "breath": "breath",
            "aed": "audio_event",
            "audio_event": "audio_event",
            "event_unk": "other",
            "other": "other",
            "speech": "",
            "<|Speech|>": "",
            "": "",
            None: "",
        }
        for raw, expected in cases.items():
            self.assertEqual(normalize_event_id(raw), expected, msg=f"raw={raw!r}")

    def test_normalize_event_ids_dedupes_and_orders(self) -> None:
        self.assertEqual(
            normalize_event_ids(["laughter", "<|Applause|>", "bgm", "aed", "event_unk", "music", "bogus"]),
            ["laughter", "applause", "music", "audio_event", "other"],
        )
        self.assertEqual(normalize_event_ids(["cough", "cough", "cry"]), ["cough", "cry"])
        self.assertEqual(normalize_event_ids([]), [])

    def test_extract_embedded_event_tags(self) -> None:
        self.assertEqual(
            extract_embedded_event_tags("<|zh|><|HAPPY|>哈哈<|Laughter|>"),
            ["zh", "HAPPY", "Laughter"],
        )
        self.assertEqual(extract_embedded_event_tags("plain text without tags"), [])
        self.assertEqual(extract_embedded_event_tags(""), [])

    def test_recognition_result_carries_events(self) -> None:
        rec = RecognitionResult(text="hi")
        self.assertEqual(rec.events, [])
        rec2 = RecognitionResult(text="ha", events=normalize_event_ids(["<|Laughter|>"]))
        self.assertEqual(rec2.events, ["laughter"])


if __name__ == "__main__":
    unittest.main()
