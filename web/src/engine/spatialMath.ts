import type { SpatialAnchor } from '../types/holovoice'

/**
 * Spatial ergonomics constants aligned with HoloVoice XR PICO OS 6 calibration (#41):
 * - Off-FOV directional chevron engages at >= 32 degrees from viewer head yaw.
 * - Caption card hangs 0.35m below speaker head anchor in yaw-only billboard coordinates.
 * - Exponential moving average alpha = 0.15 damps spatial jitter.
 */
export const FOV_HALF_ANGLE_DEG = 32
export const CARD_VERTICAL_OFFSET_M = -0.35
export const EMA_ALPHA = 0.15

export interface StageProjection {
  visible: boolean
  relYawDeg: number
  xPct: number
  yPct: number
  depthScale: number
  offFovDirection: 'left' | 'right' | null
  offFovAngleDeg: number
}

export function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value))
}

export function normalizeAngleDeg(deg: number): number {
  let result = ((deg + 180) % 360 + 360) % 360 - 180
  if (result === -180) result = 180
  return result
}

export function sphericalToCartesian(
  azimuthDeg: number,
  elevationDeg: number,
  distanceM: number,
): { x: number; y: number; z: number } {
  const az = (azimuthDeg * Math.PI) / 180
  const el = (elevationDeg * Math.PI) / 180
  return {
    x: Number((Math.sin(az) * Math.cos(el) * distanceM).toFixed(3)),
    y: Number((Math.sin(el) * distanceM).toFixed(3)),
    z: Number((-Math.cos(az) * Math.cos(el) * distanceM).toFixed(3)),
  }
}

export function projectSpeakerToStage(
  anchor: SpatialAnchor,
  headYawDeg: number,
  headPitchDeg = 0,
): StageProjection {
  const relYawDeg = normalizeAngleDeg(anchor.azimuthDeg - headYawDeg)
  const relPitchDeg = anchor.elevationDeg - headPitchDeg
  const absYaw = Math.abs(relYawDeg)
  const visible = absYaw <= FOV_HALF_ANGLE_DEG

  // Map [-FOV_HALF_ANGLE_DEG, +FOV_HALF_ANGLE_DEG] -> [23%, 73%] leaving generous side lanes for Off-FOV edge chips
  const xPct = clamp(48 + (relYawDeg / FOV_HALF_ANGLE_DEG) * 25, 16, 78)
  // Higher elevation maps higher on stage; keep ample clearance below top compass and above docked Self pill
  const yPct = clamp(48 - relPitchDeg * 1.15, 34, 62)
  // Nearer speakers render subtly larger (depth cues without visual chaos)
  const depthScale = clamp(1.12 - (anchor.distanceM - 1.4) * 0.08, 0.88, 1.12)

  return {
    visible,
    relYawDeg: Number(relYawDeg.toFixed(1)),
    xPct: Number(xPct.toFixed(2)),
    yPct: Number(yPct.toFixed(2)),
    depthScale: Number(depthScale.toFixed(3)),
    offFovDirection: visible ? null : relYawDeg < 0 ? 'left' : 'right',
    offFovAngleDeg: Math.round(absYaw),
  }
}

export function stagePointToAnchor(
  xPct: number,
  yPct: number,
  headYawDeg: number,
  previous: SpatialAnchor,
): SpatialAnchor {
  const clampedX = clamp(xPct, 14, 82)
  const clampedY = clamp(yPct, 30, 66)
  const relYaw = ((clampedX - 48) / 25) * FOV_HALF_ANGLE_DEG
  const azimuthDeg = Number(normalizeAngleDeg(headYawDeg + relYaw).toFixed(1))
  const elevationDeg = Number(clamp((48 - clampedY) / 1.15, -18, 22).toFixed(1))
  const coords = sphericalToCartesian(azimuthDeg, elevationDeg, previous.distanceM)

  return {
    ...previous,
    azimuthDeg,
    elevationDeg,
    pinned: true,
    ...coords,
  }
}

export function smoothAnchor(
  previous: SpatialAnchor,
  target: SpatialAnchor,
  alpha = EMA_ALPHA,
): SpatialAnchor {
  const azimuthDeg = Number(
    (previous.azimuthDeg + (target.azimuthDeg - previous.azimuthDeg) * alpha).toFixed(2),
  )
  const elevationDeg = Number(
    (previous.elevationDeg + (target.elevationDeg - previous.elevationDeg) * alpha).toFixed(2),
  )
  const distanceM = Number(
    (previous.distanceM + (target.distanceM - previous.distanceM) * alpha).toFixed(3),
  )
  const coords = sphericalToCartesian(azimuthDeg, elevationDeg, distanceM)
  return {
    ...target,
    azimuthDeg,
    elevationDeg,
    distanceM,
    ...coords,
  }
}
