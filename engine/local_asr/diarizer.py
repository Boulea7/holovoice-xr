"""Online cosine-similarity speaker diarizer for HoloVoice XR local ASR worker.

Supports neural embeddings from sherpa-onnx (3D-Speaker CAM++ / WeSpeaker) when available,
and falls back to a deterministic 32-band Goertzel spectral voiceprint so offline testing
and lightweight deployments run with zero external dependencies.
"""

from __future__ import annotations

import math
import struct
import time
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Sequence, Tuple


def pcm16_to_floats(pcm: bytes) -> List[float]:
    """Decode little-endian signed 16-bit mono PCM bytes to [-1.0, 1.0] floats."""
    n = len(pcm) // 2
    if n == 0:
        return []
    ints = struct.unpack(f"<{n}h", pcm[: n * 2])
    return [v / 32768.0 for v in ints]


def split_stereo_pcm16(pcm: bytes) -> Tuple[bytes, bytes]:
    """Split interleaved stereo 16-bit LE PCM into (left_mono, right_mono)."""
    frames = len(pcm) // 4
    if frames == 0:
        return b"", b""
    left = bytearray(frames * 2)
    right = bytearray(frames * 2)
    for i in range(frames):
        left[i * 2 : i * 2 + 2] = pcm[i * 4 : i * 4 + 2]
        right[i * 2 : i * 2 + 2] = pcm[i * 4 + 2 : i * 4 + 4]
    return bytes(left), bytes(right)


def compute_energy_db(samples: Sequence[float]) -> float:
    """Compute RMS level in dBFS."""
    if not samples:
        return -96.0
    mean_sq = sum(s * s for s in samples) / len(samples)
    rms = math.sqrt(mean_sq)
    if rms <= 1e-6:
        return -96.0
    return round(20.0 * math.log10(rms), 2)


def normalize_vector(vec: Sequence[float]) -> List[float]:
    """Return an L2-normalized float list."""
    if not vec:
        return []
    norm = math.sqrt(sum(v * v for v in vec))
    if norm == 0.0:
        return [0.0 for _ in vec]
    return [float(v / norm) for v in vec]


def cosine_similarity(a: Sequence[float], b: Sequence[float]) -> float:
    """Compute cosine similarity in [-1.0, 1.0] between two equal-length vectors."""
    if not a or len(a) != len(b):
        return 0.0
    dot = sum(x * y for x, y in zip(a, b))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    if na == 0.0 or nb == 0.0:
        return 0.0
    return max(-1.0, min(1.0, dot / (na * nb)))


def extract_spectral_embedding(samples: Sequence[float], sample_rate: int = 16000, dims: int = 32) -> List[float]:
    """Extract a deterministic 32-band Goertzel spectral energy voiceprint (pure Python)."""
    if not samples or dims <= 0:
        return []
    max_samples = 2048
    stride = max(1, len(samples) // max_samples)
    win = [samples[i] for i in range(0, len(samples), stride)]
    eff_rate = float(sample_rate) / float(stride)
    n = len(win)
    if n < 16:
        out = [0.0] * dims
        out[0] = 1.0
        return out

    # Hann window
    denom = float(n - 1)
    for i in range(n):
        win[i] *= 0.5 * (1.0 - math.cos(2.0 * math.pi * i / denom))

    min_f = 85.0
    max_f = min(3800.0, eff_rate * 0.45)
    if max_f <= min_f:
        max_f = min_f + 500.0
    log_min = math.log(min_f)
    log_max = math.log(max_f)

    vec: List[float] = []
    n_sq = float(n * n)
    for b in range(dims):
        frac = b / max(dims - 1, 1)
        freq = math.exp(log_min + frac * (log_max - log_min))
        omega = 2.0 * math.pi * freq / eff_rate
        coeff = 2.0 * math.cos(omega)
        s1 = 0.0
        s2 = 0.0
        for x in win:
            s0 = x + coeff * s1 - s2
            s2 = s1
            s1 = s0
        power = max(0.0, (s1 * s1 + s2 * s2 - coeff * s1 * s2) / n_sq)
        vec.append(math.log1p(power * 1000.0))
    return normalize_vector(vec)


class SherpaSpeakerEmbedder:
    """Optional wrapper around sherpa_onnx.SpeakerEmbeddingExtractor (3D-Speaker CAM++ / WeSpeaker)."""

    def __init__(self, model_path: str = "", num_threads: int = 2, provider: str = "cpu") -> None:
        self.model_path = model_path
        self._extractor = None
        if model_path:
            try:
                import sherpa_onnx  # type: ignore

                cfg = sherpa_onnx.SpeakerEmbeddingExtractorConfig(
                    model=model_path,
                    num_threads=num_threads,
                    provider=provider,
                )
                if cfg.validate():
                    self._extractor = sherpa_onnx.SpeakerEmbeddingExtractor(cfg)
            except Exception:
                self._extractor = None

    @property
    def neural_active(self) -> bool:
        return self._extractor is not None

    def extract(self, samples: Sequence[float], sample_rate: int = 16000) -> List[float]:
        if self._extractor is not None and samples:
            stream = self._extractor.create_stream()
            stream.accept_waveform(sample_rate=sample_rate, waveform=list(samples))
            stream.input_finished()
            if self._extractor.is_ready(stream):
                emb = self._extractor.compute(stream)
                return normalize_vector(list(emb))
        return extract_spectral_embedding(samples, sample_rate=sample_rate)


@dataclass
class SpeakerProfile:
    speaker_id: str
    name: str
    is_self: bool
    centroid: List[float]
    enrolled: bool = False
    sample_count: int = 1


@dataclass
class DiarizationDecision:
    speaker_id: str
    speaker_name: str
    is_self: bool
    confidence: float
    energy_db: float
    embedding: List[float] = field(default_factory=list)


class OnlineSpeakerDiarizer:
    """Online cosine-similarity diarizer with 1.5s/0.5s windowing, 400ms flicker hysteresis,
    near-field self-bias, and optional stereo L/R channel routing."""

    def __init__(
        self,
        embedder: Optional[SherpaSpeakerEmbedder] = None,
        similarity_threshold: float = 0.72,
        self_energy_bias: float = 0.14,
        near_field_db: float = -20.0,
        hysteresis_ms: int = 400,
        hysteresis_margin: float = 0.12,
        centroid_ema: float = 0.15,
    ) -> None:
        self.embedder = embedder or SherpaSpeakerEmbedder()
        self.similarity_threshold = similarity_threshold
        self.self_energy_bias = self_energy_bias
        self.near_field_db = near_field_db
        self.hysteresis_ms = hysteresis_ms
        self.hysteresis_margin = hysteresis_margin
        self.centroid_ema = centroid_ema

        self._profiles: Dict[str, SpeakerProfile] = {}
        self._order: List[str] = []
        self._auto_index = 0
        self._last_speaker_id: Optional[str] = None
        self._last_ts_ms: int = 0

    def enroll(
        self,
        speaker_id: str = "me",
        name: str = "Me",
        is_self: bool = True,
        pcm: bytes = b"",
        sample_rate: int = 16000,
        embedding: Optional[Sequence[float]] = None,
    ) -> SpeakerProfile:
        if embedding:
            vec = normalize_vector(embedding)
        else:
            samples = pcm16_to_floats(pcm)
            vec = self.embedder.extract(samples, sample_rate=sample_rate)

        if speaker_id in self._profiles:
            prof = self._profiles[speaker_id]
            prof.name = name or prof.name
            prof.is_self = is_self
            prof.enrolled = True
            if vec:
                if len(prof.centroid) == len(vec):
                    prof.centroid = normalize_vector(
                        [0.5 * a + 0.5 * b for a, b in zip(prof.centroid, vec)]
                    )
                else:
                    prof.centroid = vec
            prof.sample_count += 1
            return prof

        prof = SpeakerProfile(
            speaker_id=speaker_id,
            name=name or speaker_id,
            is_self=is_self,
            centroid=vec,
            enrolled=True,
            sample_count=1,
        )
        self._profiles[speaker_id] = prof
        self._order.append(speaker_id)
        return prof

    def assign(
        self,
        pcm: bytes,
        sample_rate: int = 16000,
        channel_hint: str = "",
        timestamp_ms: Optional[int] = None,
        embedding: Optional[Sequence[float]] = None,
    ) -> DiarizationDecision:
        ts = timestamp_ms if timestamp_ms is not None else int(time.time() * 1000)
        samples = pcm16_to_floats(pcm)
        energy_db = compute_energy_db(samples)
        vec = normalize_vector(embedding) if embedding else self.embedder.extract(samples, sample_rate=sample_rate)

        # Dual-TX stereo left channel always routes to self.
        if channel_hint.lower() == "left":
            self_prof = self._find_self()
            if self_prof is None:
                self_prof = self.enroll(speaker_id="me", name="Me", is_self=True, embedding=vec)
            self._last_speaker_id = self_prof.speaker_id
            self._last_ts_ms = ts
            return DiarizationDecision(
                speaker_id=self_prof.speaker_id,
                speaker_name=self_prof.name,
                is_self=True,
                confidence=0.96,
                energy_db=energy_db,
                embedding=vec,
            )

        best_id: Optional[str] = None
        best_score = -2.0
        best_sim = -2.0
        last_score = -2.0

        for spk_id in self._order:
            prof = self._profiles[spk_id]
            if not vec or len(prof.centroid) != len(vec):
                continue
            sim = cosine_similarity(prof.centroid, vec)
            score = sim
            if prof.is_self and energy_db >= self.near_field_db:
                score = min(1.0, score + self.self_energy_bias)
            if spk_id == self._last_speaker_id:
                last_score = score
            if score > best_score:
                best_score = score
                best_sim = sim
                best_id = spk_id

        # 400ms flicker hysteresis
        if (
            best_id is not None
            and self._last_speaker_id is not None
            and best_id != self._last_speaker_id
            and (ts - self._last_ts_ms) < self.hysteresis_ms
            and last_score >= self.similarity_threshold * 0.85
            and (best_score - last_score) < self.hysteresis_margin
        ):
            best_id = self._last_speaker_id
            best_score = last_score

        if best_id is not None and best_score >= self.similarity_threshold:
            prof = self._profiles[best_id]
            alpha = self.centroid_ema
            prof.centroid = normalize_vector(
                [(1.0 - alpha) * a + alpha * b for a, b in zip(prof.centroid, vec)]
            )
            prof.sample_count += 1
            self._last_speaker_id = prof.speaker_id
            self._last_ts_ms = ts
            return DiarizationDecision(
                speaker_id=prof.speaker_id,
                speaker_name=prof.name,
                is_self=prof.is_self,
                confidence=round(max(0.5, min(0.99, max(best_sim, best_score))), 2),
                energy_db=energy_db,
                embedding=vec,
            )

        self._auto_index += 1
        new_id = f"spk-{self._auto_index}"
        new_name = f"Speaker {chr(ord('A') + ((self._auto_index - 1) % 26))}"
        prof = SpeakerProfile(
            speaker_id=new_id,
            name=new_name,
            is_self=False,
            centroid=vec,
            enrolled=False,
            sample_count=1,
        )
        self._profiles[new_id] = prof
        self._order.append(new_id)
        self._last_speaker_id = new_id
        self._last_ts_ms = ts
        return DiarizationDecision(
            speaker_id=prof.speaker_id,
            speaker_name=prof.name,
            is_self=False,
            confidence=0.84,
            energy_db=energy_db,
            embedding=vec,
        )

    def _find_self(self) -> Optional[SpeakerProfile]:
        if "me" in self._profiles:
            return self._profiles["me"]
        for spk_id in self._order:
            if self._profiles[spk_id].is_self:
                return self._profiles[spk_id]
        return None
