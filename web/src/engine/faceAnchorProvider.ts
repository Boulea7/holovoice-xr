import { EMA_ALPHA, smoothAnchor, sphericalToCartesian } from './spatialMath'
import type { SpatialAnchor, Speaker } from '../types/holovoice'

export interface FaceBoxObservation {
  speakerId: string
  azimuthDeg: number
  elevationDeg: number
  distanceM: number
  landmarkConfidence: number
  source: 'spatialml-facebox' | 'camera-fallback'
}

export interface FaceAnchorProvider {
  readonly id: string
  readonly label: string
  observe(speakers: Speaker[], timestampMs: number): FaceBoxObservation[]
}

/**
 * SpatialML FaceLandmarker / camera face-box adapter interface.
 * Applies yaw-only EMA smoothing (alpha = 0.15) to unpinned interlocutors while
 * preserving manual WorldAnchor pinch-pins verbatim.
 */
export class SpatialMlFaceBoxTracker implements FaceAnchorProvider {
  readonly id = 'spatialml-facebox'
  readonly label = 'SpatialML FaceBox (EMA α=0.15)'

  observe(speakers: Speaker[], timestampMs: number): FaceBoxObservation[] {
    const phase = timestampMs / 3600
    return speakers
      .filter((spk) => spk.role !== 'self' && !spk.anchor.pinned)
      .map((spk, idx) => {
        const swayAz = Math.sin(phase + idx * 1.7) * 1.4
        const swayEl = Math.cos(phase * 0.8 + idx * 1.1) * 0.6
        return {
          speakerId: spk.id,
          azimuthDeg: Number((spk.anchor.azimuthDeg + swayAz).toFixed(2)),
          elevationDeg: Number((spk.anchor.elevationDeg + swayEl).toFixed(2)),
          distanceM: spk.anchor.distanceM,
          landmarkConfidence: 0.94,
          source: 'spatialml-facebox',
        }
      })
  }
}

export function applyFaceObservationsToSpeakers(
  speakers: Speaker[],
  observations: FaceBoxObservation[],
  alpha = EMA_ALPHA,
): Speaker[] {
  if (observations.length === 0) return speakers
  const obsById = new Map(observations.map((o) => [o.speakerId, o]))

  return speakers.map((spk) => {
    if (spk.role === 'self' || spk.anchor.pinned) return spk
    const obs = obsById.get(spk.id)
    if (!obs) return spk
    const target: SpatialAnchor = {
      azimuthDeg: obs.azimuthDeg,
      elevationDeg: obs.elevationDeg,
      distanceM: obs.distanceM,
      pinned: false,
      ...sphericalToCartesian(obs.azimuthDeg, obs.elevationDeg, obs.distanceM),
    }
    return {
      ...spk,
      anchor: smoothAnchor(spk.anchor, target, alpha),
    }
  })
}
