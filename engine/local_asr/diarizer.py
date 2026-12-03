"""Unified 192-dim CAM++ online speaker diarizer for HoloVoice XR local ASR worker.

Uses sherpa-onnx SpeakerEmbeddingExtractor with 3D-Speaker CAM++
(3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx -> 192-dim L2-normalized vector)
so Mac local_asr, Go holovoice-daemon, and Space Pro on-device Android share the exact same
192-dim embedding space with zero split-brain mismatch.
"""

from __future__ import annotations

import math
import os
import struct
import time
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Sequence, Tuple

CAMPLUSPLUS_DIM = 192
DEFAULT_MODEL_DIR = os.path.expanduser("~/.cache/holovoice-models")
DEFAULT_CAMPP_FILENAME = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"


def pcm16_to_floats(pcm: bytes) -> List[float]:
    """Decode little-endian signed 16-bit mono PCM bytes to [-1.0, 1.0] floats."""
    n = len(pcm) // 2
    if n == 0:
        return []
    ints = struct.unpack(f"<{n}h", pcm[: n * 2])
    return [v / 32768.0 for v in ints]


def floats_to_pcm16(samples: Sequence[float]) -> bytes:
    """Encode [-1.0, 1.0] floats back to little-endian signed 16-bit mono PCM bytes."""
    if not samples:
        return b""
    clamped = [int(max(-32768, min(32767, round(s * 32767.0)))) for s in samples]
    return struct.pack(f"<{len(clamped)}h", *clamped)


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


def validate_campp_embedding(vec: Sequence[float]) -> List[float]:
    """Validate that vec is a finite non-zero 192-dim CAM++ vector and return L2-normalized copy."""
    if len(vec) != CAMPLUSPLUS_DIM:
        raise ValueError(f"expected {CAMPLUSPLUS_DIM}-dim CAM++ embedding, got {len(vec)}")
    total_sq = 0.0
    for x in vec:
        fx = float(x)
        if math.isnan(fx) or math.isinf(fx):
            raise ValueError("CAM++ embedding contains NaN/Inf")
        total_sq += fx * fx
    if total_sq <= 1e-12:
        raise ValueError("CAM++ embedding has zero L2 norm")
    inv = 1.0 / math.sqrt(total_sq)
    return [float(x) * inv for x in vec]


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


def discover_campp_model(model_dir: str = "") -> str:
    """Auto-discover the verified 3D-Speaker CAM++ ONNX model in model_dir."""
    base = os.path.expanduser(model_dir or os.environ.get("HOLOVOICE_MODEL_DIR", "") or DEFAULT_MODEL_DIR)
    candidates = [
        os.path.join(base, DEFAULT_CAMPP_FILENAME),
        os.path.join(base, "3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx"),
    ]
    for path in candidates:
        if os.path.isfile(path):
            return path
    return ""


class SherpaSpeakerEmbedder:
    """Wrapper around sherpa_onnx.SpeakerEmbeddingExtractor (3D-Speaker CAM++ 192-dim).

    Never silently falls back to incompatible 32-dim spectral vectors.
    """

    embedding_dim = CAMPLUSPLUS_DIM

    def __init__(
        self,
        model_path: str = "",
        model_dir: str = "",
        num_threads: int = 2,
        provider: str = "cpu",
    ) -> None:
        resolved = model_path.strip() if model_path else discover_campp_model(model_dir)
        self.model_path = resolved
        self.load_error = ""
        self._extractor = None
        if resolved and os.path.isfile(resolved):
            try:
                import sherpa_onnx  # type: ignore

                cfg = sherpa_onnx.SpeakerEmbeddingExtractorConfig(
                    model=resolved,
                    num_threads=num_threads,
                    provider=provider,
                )
                if cfg.validate():
                    self._extractor = sherpa_onnx.SpeakerEmbeddingExtractor(cfg)
                    dim = getattr(self._extractor, "dim", CAMPLUSPLUS_DIM)
                    if dim and dim != CAMPLUSPLUS_DIM:
                        self.load_error = f"loaded speaker model dim={dim}, expected {CAMPLUSPLUS_DIM}"
                        self._extractor = None
                else:
                    self.load_error = f"invalid sherpa-onnx speaker model config for {resolved}"
            except Exception as exc:  # pragma: no cover - depends on local sherpa-onnx install
                self._extractor = None
                self.load_error = str(exc)
        elif resolved:
            self.load_error = f"CAM++ speaker model not found at {resolved}"
        else:
            self.load_error = f"CAM++ model ({DEFAULT_CAMPP_FILENAME}) not found in {DEFAULT_MODEL_DIR}"

    @property
    def neural_active(self) -> bool:
        return self._extractor is not None

    def extract(self, samples: Sequence[float], sample_rate: int = 16000) -> List[float]:
        """Extract a verified 192-dim CAM++ speaker embedding or raise RuntimeError if unavailable."""
        if not samples:
            raise ValueError("cannot extract CAM++ embedding from empty audio")
        if self._extractor is None:
            raise RuntimeError(
                f"192-dim CAM++ speaker embedder unavailable ({self.load_error}). "
                f"Install sherpa-onnx and provide --speaker-model {DEFAULT_CAMPP_FILENAME}."
            )
        stream = self._extractor.create_stream()
        stream.accept_waveform(sample_rate=sample_rate, waveform=list(samples))
        stream.input_finished()
        if not self._extractor.is_ready(stream):
            raise ValueError("audio clip too short for CAM++ embedding extraction")
        emb = self._extractor.compute(stream)
        return validate_campp_embedding(list(emb))

    def extract_optional(self, samples: Sequence[float], sample_rate: int = 16000) -> List[float]:
        """Return 192-dim CAM++ embedding when neural model is ready, else empty list (never a wrong-dim vector)."""
        if not self.neural_active or not samples:
            return []
        try:
            return self.extract(samples, sample_rate=sample_rate)
        except Exception:
            return []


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
    """Unified 192-dim CAM++ online cosine-similarity diarizer with 400ms flicker hysteresis,
    near-field self-bias (suppressed for interlocutor_mic), and short-utterance guard."""

    def __init__(
        self,
        embedder: Optional[SherpaSpeakerEmbedder] = None,
        similarity_threshold: float = 0.52,
        self_energy_bias: float = 0.10,
        near_field_db: float = -20.0,
        hysteresis_ms: int = 400,
        hysteresis_margin: float = 0.10,
        centroid_ema: float = 0.15,
        min_enroll_duration_ms: int = 500,
        min_enroll_energy_db: float = -55.0,
        min_cluster_duration_ms: int = 1000,
    ) -> None:
        self.embedder = embedder or SherpaSpeakerEmbedder()
        self.similarity_threshold = similarity_threshold
        self.self_energy_bias = self_energy_bias
        self.near_field_db = near_field_db
        self.hysteresis_ms = hysteresis_ms
        self.hysteresis_margin = hysteresis_margin
        self.centroid_ema = centroid_ema
        self.min_enroll_duration_ms = min_enroll_duration_ms
        self.min_enroll_energy_db = min_enroll_energy_db
        self.min_cluster_duration_ms = min_cluster_duration_ms

        self._profiles: Dict[str, SpeakerProfile] = {}
        self._order: List[str] = []
        self._auto_index = 0
        self._last_speaker_id: Optional[str] = None
        self._last_ts_ms: int = 0

    def extract_embedding_from_pcm(self, pcm: bytes, sample_rate: int = 16000) -> List[float]:
        """Validate non-empty, non-silent PCM and extract a unified 192-dim CAM++ embedding."""
        if not pcm:
            raise ValueError("empty PCM audio; real speech is required")
        samples = pcm16_to_floats(pcm)
        dur_ms = int(len(samples) * 1000 / max(sample_rate, 1))
        if dur_ms < self.min_enroll_duration_ms:
            raise ValueError(f"audio too short ({dur_ms}ms < {self.min_enroll_duration_ms}ms)")
        energy_db = compute_energy_db(samples)
        if energy_db < self.min_enroll_energy_db:
            raise ValueError(f"audio is silent ({energy_db:.1f} dBFS < {self.min_enroll_energy_db:.1f} dBFS)")
        return self.embedder.extract(samples, sample_rate=sample_rate)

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
            vec = validate_campp_embedding(embedding)
        else:
            vec = self.extract_embedding_from_pcm(pcm, sample_rate=sample_rate)

        if speaker_id in self._profiles:
            prof = self._profiles[speaker_id]
            prof.name = name or prof.name
            prof.is_self = is_self
            prof.enrolled = True
            if len(prof.centroid) == CAMPLUSPLUS_DIM:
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
        source_role: str = "",
        speaker_hint: str = "",
        speaker_name: str = "",
        timestamp_ms: Optional[int] = None,
        embedding: Optional[Sequence[float]] = None,
    ) -> DiarizationDecision:
        ts = timestamp_ms if timestamp_ms is not None else int(time.time() * 1000)
        samples = pcm16_to_floats(pcm)
        dur_ms = int(len(samples) * 1000 / max(sample_rate, 1))
        energy_db = compute_energy_db(samples)

        vec: List[float] = []
        if embedding:
            if len(embedding) == CAMPLUSPLUS_DIM:
                vec = validate_campp_embedding(embedding)
        else:
            vec = self.embedder.extract_optional(samples, sample_rate=sample_rate)

        is_interlocutor_mic = (
            source_role.strip().lower() == "interlocutor_mic"
            or channel_hint.strip().lower() == "right"
        )
        allow_centroid_update = dur_ms <= 0 or dur_ms >= self.min_cluster_duration_ms

        # Explicit non-self speaker hint (e.g. Phone Companion named speaker).
        hint = speaker_hint.strip()
        if hint and not (is_interlocutor_mic and hint.lower() == "me"):
            if hint in self._profiles:
                prof = self._profiles[hint]
                if not (is_interlocutor_mic and prof.is_self):
                    if len(vec) == CAMPLUSPLUS_DIM and allow_centroid_update:
                        if len(prof.centroid) == CAMPLUSPLUS_DIM:
                            alpha = self.centroid_ema
                            prof.centroid = normalize_vector(
                                [(1.0 - alpha) * a + alpha * b for a, b in zip(prof.centroid, vec)]
                            )
                        else:
                            prof.centroid = vec
                        prof.sample_count += 1
                    self._last_speaker_id = prof.speaker_id
                    self._last_ts_ms = ts
                    return DiarizationDecision(
                        speaker_id=prof.speaker_id,
                        speaker_name=prof.name,
                        is_self=prof.is_self,
                        confidence=0.92,
                        energy_db=energy_db,
                        embedding=vec,
                    )
            prof = SpeakerProfile(
                speaker_id=hint,
                name=speaker_name.strip() or hint,
                is_self=(not is_interlocutor_mic and hint.lower() == "me"),
                centroid=vec,
                enrolled=False,
                sample_count=1,
            )
            self._profiles[hint] = prof
            self._order.append(hint)
            self._last_speaker_id = hint
            self._last_ts_ms = ts
            return DiarizationDecision(
                speaker_id=prof.speaker_id,
                speaker_name=prof.name,
                is_self=prof.is_self,
                confidence=0.90,
                energy_db=energy_db,
                embedding=vec,
            )

        # Dual-TX stereo left channel always routes to wearer ("me").
        if not is_interlocutor_mic and channel_hint.strip().lower() == "left":
            self_prof = self._find_self()
            if self_prof is None:
                self_prof = SpeakerProfile(
                    speaker_id="me",
                    name="Me",
                    is_self=True,
                    centroid=vec,
                    enrolled=len(vec) == CAMPLUSPLUS_DIM,
                    sample_count=1,
                )
                self._profiles["me"] = self_prof
                self._order.append("me")
            elif len(vec) == CAMPLUSPLUS_DIM and allow_centroid_update:
                if len(self_prof.centroid) == CAMPLUSPLUS_DIM:
                    alpha = self.centroid_ema
                    self_prof.centroid = normalize_vector(
                        [(1.0 - alpha) * a + alpha * b for a, b in zip(self_prof.centroid, vec)]
                    )
                else:
                    self_prof.centroid = vec
                self_prof.sample_count += 1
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

        if len(vec) == CAMPLUSPLUS_DIM:
            for spk_id in self._order:
                prof = self._profiles[spk_id]
                if is_interlocutor_mic and prof.is_self:
                    continue
                if len(prof.centroid) != CAMPLUSPLUS_DIM:
                    continue
                sim = cosine_similarity(prof.centroid, vec)
                score = sim
                if not is_interlocutor_mic and prof.is_self and energy_db >= self.near_field_db:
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
                last_prof = self._profiles.get(self._last_speaker_id)
                if last_prof is not None and not (is_interlocutor_mic and last_prof.is_self):
                    best_id = self._last_speaker_id
                    best_score = last_score

            if best_id is not None and best_score >= self.similarity_threshold:
                prof = self._profiles[best_id]
                if allow_centroid_update:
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

            # Avoid spawning spurious clusters on short <1.0s backchannels.
            if not allow_centroid_update and best_id is not None:
                prof = self._profiles[best_id]
                self._last_speaker_id = prof.speaker_id
                self._last_ts_ms = ts
                return DiarizationDecision(
                    speaker_id=prof.speaker_id,
                    speaker_name=prof.name,
                    is_self=prof.is_self,
                    confidence=round(max(0.5, min(0.90, best_sim)), 2),
                    energy_db=energy_db,
                    embedding=vec,
                )

        # Fallback when CAM++ embedding unavailable: reuse last eligible speaker.
        if not vec:
            if not is_interlocutor_mic and energy_db >= self.near_field_db:
                self_prof = self._find_self()
                if self_prof is not None:
                    self._last_speaker_id = self_prof.speaker_id
                    self._last_ts_ms = ts
                    return DiarizationDecision(
                        speaker_id=self_prof.speaker_id,
                        speaker_name=self_prof.name,
                        is_self=True,
                        confidence=0.85,
                        energy_db=energy_db,
                        embedding=[],
                    )
            if self._last_speaker_id and self._last_speaker_id in self._profiles:
                last_prof = self._profiles[self._last_speaker_id]
                if not (is_interlocutor_mic and last_prof.is_self):
                    self._last_ts_ms = ts
                    return DiarizationDecision(
                        speaker_id=last_prof.speaker_id,
                        speaker_name=last_prof.name,
                        is_self=last_prof.is_self,
                        confidence=0.80,
                        energy_db=energy_db,
                        embedding=[],
                    )

        self._auto_index += 1
        new_id = f"spk-{self._auto_index}"
        new_name = speaker_name.strip() or f"Speaker {self._auto_index}"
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
