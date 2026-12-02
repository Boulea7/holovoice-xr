"""Unit & local-transport integration tests for engine/local_asr."""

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
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from diarizer import (  # noqa: E402
    OnlineSpeakerDiarizer,
    cosine_similarity,
    split_stereo_pcm16,
)
from worker import (  # noqa: E402
    LocalASRProcessor,
    MockEnergyBackend,
    WhisperCppBridgeBackend,
    make_http_server,
    make_unix_server,
    wrap_pcm16_as_wav,
)


def make_sine_pcm16(freq_hz: float, duration_sec: float = 0.4, amp: float = 0.5, sample_rate: int = 16000) -> bytes:
    n = int(sample_rate * duration_sec)
    samples = [
        int(max(-32767, min(32767, amp * 32767.0 * math.sin(2.0 * math.pi * freq_hz * i / sample_rate))))
        for i in range(n)
    ]
    return struct.pack(f"<{n}h", *samples)


class TestDiarizer(unittest.TestCase):
    def test_enroll_and_cluster_distinct_voices(self) -> None:
        diarizer = OnlineSpeakerDiarizer(similarity_threshold=0.72)
        me_pcm = make_sine_pcm16(180.0, amp=0.6)
        other_pcm = make_sine_pcm16(1650.0, amp=0.25)

        diarizer.enroll(speaker_id="me", name="Me", is_self=True, pcm=me_pcm)

        d_me = diarizer.assign(me_pcm, timestamp_ms=1000)
        self.assertEqual(d_me.speaker_id, "me")
        self.assertTrue(d_me.is_self)
        self.assertGreaterEqual(d_me.confidence, 0.85)

        # Past 400ms hysteresis window, distinctly different spectrum clusters as a new interlocutor.
        d_other = diarizer.assign(other_pcm, timestamp_ms=2000)
        self.assertNotEqual(d_other.speaker_id, "me")
        self.assertFalse(d_other.is_self)

        # Repeating other voice reuses the same cluster ID.
        d_other2 = diarizer.assign(other_pcm, timestamp_ms=3000)
        self.assertEqual(d_other2.speaker_id, d_other.speaker_id)

    def test_hysteresis_prevents_short_flicker(self) -> None:
        diarizer = OnlineSpeakerDiarizer(similarity_threshold=0.70, hysteresis_ms=400, hysteresis_margin=0.15)
        e1 = [1.0, 0.0, 0.0, 0.0]
        e2 = [0.80, 0.60, 0.0, 0.0]
        diarizer.enroll(speaker_id="me", name="Me", is_self=True, embedding=e1)
        diarizer.enroll(speaker_id="alice", name="Alice", is_self=False, embedding=e2)

        d1 = diarizer.assign(make_sine_pcm16(200, amp=0.1), timestamp_ms=1000, embedding=e1)
        self.assertEqual(d1.speaker_id, "me")

        # Within 150ms, a slightly closer vector to alice shouldn't flip speaker inside hysteresis margin.
        borderline = [0.90, 0.435, 0.0, 0.0]
        d2 = diarizer.assign(make_sine_pcm16(200, amp=0.1), timestamp_ms=1150, embedding=borderline)
        self.assertEqual(d2.speaker_id, "me")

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

        diarizer = OnlineSpeakerDiarizer()
        dec = diarizer.assign(left_out, channel_hint="left", timestamp_ms=1000)
        self.assertEqual(dec.speaker_id, "me")
        self.assertTrue(dec.is_self)
        self.assertAlmostEqual(cosine_similarity([1.0, 0.0], [1.0, 0.0]), 1.0)


class TestWorkerTransports(unittest.TestCase):
    def test_wav_wrapper_header(self) -> None:
        pcm = make_sine_pcm16(440.0, duration_sec=0.1)
        wav = wrap_pcm16_as_wav(pcm, sample_rate=16000, channels=1)
        self.assertEqual(wav[:4], b"RIFF")
        self.assertEqual(wav[8:12], b"WAVE")
        self.assertGreater(len(wav), len(pcm))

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
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            backend = WhisperCppBridgeBackend(server_url=f"http://127.0.0.1:{port}/inference")
            res = backend.transcribe(make_sine_pcm16(300.0, duration_sec=0.15))
            self.assertEqual(res.text, "Spatial captions online via whisper.cpp")
            self.assertEqual(res.lang, "en")
            self.assertTrue(received_content_type[0].startswith("multipart/form-data; boundary="))
        finally:
            srv.shutdown()
            srv.server_close()

    def test_http_and_unix_worker_endpoints(self) -> None:
        processor = LocalASRProcessor(backend=MockEnergyBackend(), diarizer=OnlineSpeakerDiarizer())

        # 1) HTTP transport test
        http_srv = make_http_server("127.0.0.1", 0, processor)
        port = http_srv.server_address[1]
        threading.Thread(target=http_srv.serve_forever, daemon=True).start()
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/health") as r:
                health = json.loads(r.read().decode("utf-8"))
                self.assertTrue(health["ok"])
                self.assertEqual(health["backend"], "mock")

            pcm = make_sine_pcm16(260.0, duration_sec=0.2, amp=0.5)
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
                self.assertEqual(enrolled["speaker_id"], "me")

            trans_req = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/transcribe",
                data=json.dumps({
                    "pcm_b64": base64.b64encode(pcm).decode("ascii"),
                    "sample_rate_hz": 16000,
                }).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(trans_req) as r:
                out = json.loads(r.read().decode("utf-8"))
                self.assertEqual(out["speaker_id"], "me")
                self.assertTrue(out["is_self"])
                self.assertIn("Local ASR segment", out["text"])
                self.assertEqual(len(out["embedding"]), 32)
        finally:
            http_srv.shutdown()
            http_srv.server_close()

        # 2) UNIX domain socket NDJSON transport test
        with tempfile.TemporaryDirectory() as tmpdir:
            sock_path = os.path.join(tmpdir, "local-asr.sock")
            unix_srv = make_unix_server(sock_path, processor)
            threading.Thread(target=unix_srv.serve_forever, daemon=True).start()
            try:
                client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
                client.connect(sock_path)
                pcm = make_sine_pcm16(260.0, duration_sec=0.2, amp=0.5)
                msg = json.dumps({
                    "type": "audio.chunk",
                    "pcm_b64": base64.b64encode(pcm).decode("ascii"),
                    "sample_rate_hz": 16000,
                }) + "\n"
                client.sendall(msg.encode("utf-8"))
                raw_line = client.makefile("r").readline()
                client.close()
                parsed = json.loads(raw_line)
                self.assertEqual(parsed["speaker_id"], "me")
                self.assertIn("Local ASR segment", parsed["text"])
            finally:
                unix_srv.shutdown()
                unix_srv.server_close()


if __name__ == "__main__":
    unittest.main()
