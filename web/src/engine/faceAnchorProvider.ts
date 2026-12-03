import {
  CRANIUM_UPPER_CHEST_OFFSET_M,
  OneEuroFilter3D,
  SPATIAL_DEADZONE_M,
  clamp,
  normalizeAngleDeg,
  sphericalToCartesian,
} from './spatialMath'
import type { SpatialAnchor, Speaker } from '../types/holovoice'

/**
 * Real face tracking observation derived from cranium landmarks (eyes/forehead/nose bridge)
 * plus lip-motion `jawOpen` energy (0..1) for audio-visual speaker locking.
 */
export interface CraniumFaceObservation {
  faceTrackId: string
  /** Normalized cranium center X in [0, 1] (0.5 = optical center) */
  craniumNormX: number
  /** Normalized cranium center Y in [0, 1] (0.5 = optical center, NOT chin landmark 152!) */
  craniumNormY: number
  /** Normalized inter-ocular / cranium width for stable distance estimation */
  craniumWidthNorm: number
  /** Lip-motion jawOpen blendshape / mouth aperture energy in [0, 1] */
  jawOpenEnergy: number
  confidence: number
  captureTimestampMs: number
}

export interface VadEnergySample {
  timestampMs: number
  energy: number
  speakerId: string
}

/**
 * Correlates lip-motion `jawOpen` energy streams against VAD energy streams
 * to lock `SpeakerID <-> FaceTrackID` cleanly without fabricating synthetic motion.
 */
export class LipMotionVadCorrelator {
  private readonly jawHistory = new Map<string, Array<{ ts: number; energy: number }>>()
  private readonly vadHistory: VadEnergySample[] = []
  private readonly locks = new Map<string, { faceTrackId: string; score: number; lockedAtMs: number }>()

  constructor(
    private readonly windowMs = 1800,
    private readonly lockThreshold = 0.55,
  ) {}

  recordJawOpen(faceTrackId: string, jawOpenEnergy: number, timestampMs: number): void {
    const arr = this.jawHistory.get(faceTrackId) ?? []
    arr.push({ ts: timestampMs, energy: clamp(jawOpenEnergy, 0, 1) })
    const cutoff = timestampMs - this.windowMs
    while (arr.length > 0 && arr[0].ts < cutoff) arr.shift()
    this.jawHistory.set(faceTrackId, arr)
  }

  recordVad(speakerId: string, energy: number, timestampMs: number): void {
    this.vadHistory.push({ timestampMs, energy: clamp(energy, 0, 1), speakerId })
    const cutoff = timestampMs - this.windowMs
    while (this.vadHistory.length > 0 && this.vadHistory[0].timestampMs < cutoff) {
      this.vadHistory.shift()
    }
  }

  /**
   * Computes normalized temporal correlation between a speaker's recent VAD activity
   * and each tracked face's `jawOpen` motion energy.
   */
  resolveFaceTrackForSpeaker(speakerId: string, nowMs: number): string | null {
    const speakerVad = this.vadHistory.filter((s) => s.speakerId === speakerId)
    if (speakerVad.length < 3) {
      return this.locks.get(speakerId)?.faceTrackId ?? null
    }

    let bestTrackId: string | null = null
    let bestScore = -1

    for (const [trackId, jawSeries] of this.jawHistory.entries()) {
      if (jawSeries.length < 3) continue
      const score = this.computeTemporalCorrelation(speakerVad, jawSeries)
      if (score > bestScore) {
        bestScore = score
        bestTrackId = trackId
      }
    }

    if (bestTrackId && bestScore >= this.lockThreshold) {
      this.locks.set(speakerId, { faceTrackId: bestTrackId, score: bestScore, lockedAtMs: nowMs })
      return bestTrackId
    }

    return this.locks.get(speakerId)?.faceTrackId ?? null
  }

  private computeTemporalCorrelation(
    vad: VadEnergySample[],
    jaw: Array<{ ts: number; energy: number }>,
  ): number {
    let dot = 0
    let normA = 0
    let normB = 0
    for (const v of vad) {
      // Find nearest jaw sample within 160ms exposure tolerance
      let nearest: { ts: number; energy: number } | null = null
      let bestDt = 160
      for (const j of jaw) {
        const dt = Math.abs(j.ts - v.timestampMs)
        if (dt <= bestDt) {
          bestDt = dt
          nearest = j
        }
      }
      if (!nearest) continue
      dot += v.energy * nearest.energy
      normA += v.energy * v.energy
      normB += nearest.energy * nearest.energy
    }
    const denom = Math.sqrt(normA * normB)
    return denom > 1e-5 ? dot / denom : 0
  }

  reset(): void {
    this.jawHistory.clear()
    this.vadHistory.length = 0
    this.locks.clear()
  }
}

/**
 * Production cranium-derived upper-chest anchor solver with One-Euro + 2cm deadzone.
 * Never fabricates sine-wave sway when no real face observations exist.
 */
export class CraniumSpatialAnchorSolver {
  private readonly filters = new Map<string, OneEuroFilter3D>()

  constructor(
    private readonly deadzoneMeters = SPATIAL_DEADZONE_M,
    private readonly cameraHorizontalFovDeg = 86,
    private readonly cameraVerticalFovDeg = 62,
  ) {}

  anchorFromCraniumObservation(
    speakerId: string,
    obs: CraniumFaceObservation,
    viewerYawAtCaptureDeg: number,
    viewerPitchAtCaptureDeg = 0,
  ): SpatialAnchor {
    const offsetAz = (obs.craniumNormX - 0.5) * this.cameraHorizontalFovDeg
    const offsetEl = (0.5 - obs.craniumNormY) * this.cameraVerticalFovDeg
    // Stable distance estimate from inter-ocular / cranium width (~0.13 normalized width ~= 1.65m)
    const distanceM = clamp(0.215 / Math.max(obs.craniumWidthNorm, 0.05), 0.9, 3.6)

    const worldAz = Number(normalizeAngleDeg(viewerYawAtCaptureDeg + offsetAz).toFixed(2))
    const worldEl = Number(clamp(viewerPitchAtCaptureDeg + offsetEl, -22, 22).toFixed(2))
    const rawPos = sphericalToCartesian(worldAz, worldEl, distanceM, CRANIUM_UPPER_CHEST_OFFSET_M)

    let filter = this.filters.get(speakerId)
    if (!filter) {
      filter = new OneEuroFilter3D(this.deadzoneMeters)
      this.filters.set(speakerId, filter)
    }
    const smoothed = filter.filter(rawPos, obs.captureTimestampMs)

    return {
      azimuthDeg: worldAz,
      elevationDeg: worldEl,
      distanceM: Number(distanceM.toFixed(2)),
      pinned: false,
      x: smoothed.x,
      y: smoothed.y,
      z: smoothed.z,
      faceTrackId: obs.faceTrackId,
      source: 'face_stage',
    }
  }

  applyRealObservations(
    speakers: Speaker[],
    observationsBySpeakerId: Map<string, CraniumFaceObservation>,
    viewerYawAtCaptureDeg: number,
  ): Speaker[] {
    if (observationsBySpeakerId.size === 0) return speakers
    return speakers.map((spk) => {
      if (spk.role === 'self' || spk.anchor.pinned) return spk
      const obs = observationsBySpeakerId.get(spk.id)
      if (!obs) return spk
      return {
        ...spk,
        anchor: this.anchorFromCraniumObservation(spk.id, obs, viewerYawAtCaptureDeg),
      }
    })
  }

  reset(): void {
    this.filters.clear()
  }
}
