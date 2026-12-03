import type { SpatialAnchor } from '../types/holovoice'

/**
 * Production spatial ergonomics constants for HoloVoice XR:
 * - Off-FOV directional chevron engages at >= 32 degrees from viewer head yaw.
 * - Caption card hangs 0.32m below cranium center (upper-chest pose, NEVER chin landmark 152,
 *   so captions do not bounce vertically when the speaker opens their jaw!).
 * - 2cm (0.02m) spatial deadzone + One-Euro adaptive low-pass filter eliminates micro-jitter.
 */
export const FOV_HALF_ANGLE_DEG = 32
export const CRANIUM_UPPER_CHEST_OFFSET_M = -0.32
export const SPATIAL_DEADZONE_M = 0.02

export interface RadialSeatPreset {
  clockHour: '9' | '10' | '12' | '2' | '3'
  azimuthDeg: number
  elevationDeg: number
  distanceM: number
}

export const RADIAL_SEAT_PRESETS: readonly RadialSeatPreset[] = [
  { clockHour: '9', azimuthDeg: -56, elevationDeg: -4, distanceM: 1.75 },
  { clockHour: '10', azimuthDeg: -26, elevationDeg: -4, distanceM: 1.65 },
  { clockHour: '12', azimuthDeg: 0, elevationDeg: -4, distanceM: 1.65 },
  { clockHour: '2', azimuthDeg: 26, elevationDeg: -4, distanceM: 1.65 },
  { clockHour: '3', azimuthDeg: 56, elevationDeg: -4, distanceM: 1.75 },
]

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
  let result = (((deg + 180) % 360) + 360) % 360 - 180
  if (result === -180) result = 180
  return result
}

export function sphericalToCartesian(
  azimuthDeg: number,
  elevationDeg: number,
  distanceM: number,
  verticalOffsetM = CRANIUM_UPPER_CHEST_OFFSET_M,
): { x: number; y: number; z: number } {
  const az = (azimuthDeg * Math.PI) / 180
  const el = (elevationDeg * Math.PI) / 180
  return {
    x: Number((Math.sin(az) * Math.cos(el) * distanceM).toFixed(3)),
    y: Number((Math.sin(el) * distanceM + verticalOffsetM).toFixed(3)),
    z: Number((-Math.cos(az) * Math.cos(el) * distanceM).toFixed(3)),
  }
}

export function radialSeatToAnchor(preset: RadialSeatPreset): SpatialAnchor {
  return {
    azimuthDeg: preset.azimuthDeg,
    elevationDeg: preset.elevationDeg,
    distanceM: preset.distanceM,
    pinned: true,
    source: 'radial_seat',
    ...sphericalToCartesian(preset.azimuthDeg, preset.elevationDeg, preset.distanceM),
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

  const xPct = clamp(48 + (relYawDeg / FOV_HALF_ANGLE_DEG) * 26, 15, 81)
  const yPct = clamp(47 - relPitchDeg * 1.15, 32, 62)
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
  const relYaw = ((clampedX - 48) / 26) * FOV_HALF_ANGLE_DEG
  const azimuthDeg = Number(normalizeAngleDeg(headYawDeg + relYaw).toFixed(1))
  const elevationDeg = Number(clamp((47 - clampedY) / 1.15, -18, 22).toFixed(1))
  const coords = sphericalToCartesian(azimuthDeg, elevationDeg, previous.distanceM)

  return {
    ...previous,
    azimuthDeg,
    elevationDeg,
    pinned: true,
    source: 'gaze_pin',
    ...coords,
  }
}

/**
 * 1D One-Euro Filter (Casiez et al., CHI 2012) for smooth, zero-lag spatial UI anchoring.
 */
export class OneEuroFilter1D {
  private prevValue: number | null = null
  private prevDeriv = 0
  private prevTimeMs: number | null = null

  constructor(
    private readonly minCutoffHz = 1.1,
    private readonly beta = 0.35,
    private readonly dCutoffHz = 1.0,
  ) {}

  private alpha(cutoffHz: number, dtSec: number): number {
    const tau = 1 / (2 * Math.PI * cutoffHz)
    return 1 / (1 + tau / Math.max(dtSec, 1e-4))
  }

  filter(value: number, timestampMs: number): number {
    if (this.prevValue === null || this.prevTimeMs === null) {
      this.prevValue = value
      this.prevTimeMs = timestampMs
      return value
    }

    const dtSec = Math.max((timestampMs - this.prevTimeMs) / 1000, 1 / 240)
    const rawDeriv = (value - this.prevValue) / dtSec
    const aD = this.alpha(this.dCutoffHz, dtSec)
    const smoothedDeriv = aD * rawDeriv + (1 - aD) * this.prevDeriv

    const cutoff = this.minCutoffHz + this.beta * Math.abs(smoothedDeriv)
    const aX = this.alpha(cutoff, dtSec)
    const filtered = aX * value + (1 - aX) * this.prevValue

    this.prevValue = filtered
    this.prevDeriv = smoothedDeriv
    this.prevTimeMs = timestampMs
    return filtered
  }

  reset(): void {
    this.prevValue = null
    this.prevDeriv = 0
    this.prevTimeMs = null
  }
}

/**
 * 3D One-Euro Filter + 2cm deadzone to prevent stationary caption micro-jitter.
 */
export class OneEuroFilter3D {
  private readonly fx: OneEuroFilter1D
  private readonly fy: OneEuroFilter1D
  private readonly fz: OneEuroFilter1D
  private lockedPos: { x: number; y: number; z: number } | null = null

  constructor(
    private readonly deadzoneMeters = SPATIAL_DEADZONE_M,
    minCutoffHz = 1.1,
    beta = 0.35,
  ) {
    this.fx = new OneEuroFilter1D(minCutoffHz, beta)
    this.fy = new OneEuroFilter1D(minCutoffHz, beta)
    this.fz = new OneEuroFilter1D(minCutoffHz, beta)
  }

  filter(
    target: { x: number; y: number; z: number },
    timestampMs: number,
  ): { x: number; y: number; z: number } {
    if (this.lockedPos !== null) {
      const dx = target.x - this.lockedPos.x
      const dy = target.y - this.lockedPos.y
      const dz = target.z - this.lockedPos.z
      const dist = Math.hypot(dx, dy, dz)
      if (dist < this.deadzoneMeters) {
        return this.lockedPos
      }
    }

    const next = {
      x: Number(this.fx.filter(target.x, timestampMs).toFixed(3)),
      y: Number(this.fy.filter(target.y, timestampMs).toFixed(3)),
      z: Number(this.fz.filter(target.z, timestampMs).toFixed(3)),
    }
    this.lockedPos = next
    return next
  }

  reset(): void {
    this.fx.reset()
    this.fy.reset()
    this.fz.reset()
    this.lockedPos = null
  }
}
