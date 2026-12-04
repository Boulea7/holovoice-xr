package dev.holovoice.xr.spatial

import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.world.WorldAnchor
import com.pico.spatial.sense.world.WorldTrackingManager
import com.pico.spatial.sense.world.WorldTrackingResult
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import dev.holovoice.xr.model.VadTelemetry
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Multi-mode 3D speaker anchoring strategy supporting both Full Space MR Stage
 * and Shared Space / Camera-Off fallbacks seamlessly.
 */
enum class AnchoringMode(val wireId: String) {
    AUTO_FACE_STAGE("face_stage"),
    GAZE_PIN("gaze_pin"),
    RADIAL_SEAT_MAP("radial_seat"),
    PERIPHERAL_HUD("peripheral_hud"),
}

/**
 * Circular meeting seat presets (9 / 10 / 12 / 2 / 3 o'clock) for instant Shared-Space anchoring.
 */
enum class RadialSeatPreset(
    val clockHour: Int,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val distanceM: Float,
) {
    NINE_OCLOCK(9, -56f, -4f, 1.75f),
    TEN_OCLOCK(10, -26f, -4f, 1.65f),
    TWELVE_OCLOCK(12, 0f, -4f, 1.65f),
    TWO_OCLOCK(2, 26f, -4f, 1.65f),
    THREE_OCLOCK(3, 56f, -4f, 1.75f),
}

/**
 * Timestamped 6DoF HMD/Stage pose stored in [StagePoseHistory] for camera exposure-time registration.
 */
data class StagePoseSample(
    val timestampNs: Long,
    val position: Vector3,
    val rotation: Quat,
    val yawDeg: Float,
    val pitchDeg: Float,
)

/**
 * Real face tracking observation derived from cranium geometry (forehead/eyes/nose-bridge,
 * NEVER chin landmark 152) plus lip-motion `jawOpen` blendshape energy in [0, 1].
 */
data class CraniumFaceTrack(
    val faceTrackId: String,
    /** Normalized cranium center X in [0, 1] */
    val craniumNormX: Float,
    /** Normalized cranium center Y in [0, 1] (eye-line/cranium center, NOT chin landmark 152) */
    val craniumNormY: Float,
    /** Normalized inter-ocular / cranium width for distance estimation */
    val craniumWidthNorm: Float,
    /** Lip-motion jawOpen energy in [0, 1] for VAD correlation */
    val jawOpenEnergy: Float,
    val confidence: Float,
    val captureTimestampNs: Long,
)

/**
 * Exposure-time pose ring buffer (`StagePoseHistory.atCapture`) that interpolates
 * HMD 6DoF pose (position lerp + quaternion slerp) at the exact camera frame timestamp
 * so head movement never smears face-to-world speaker registration.
 */
class StagePoseHistory(
    private val capacity: Int = 180,
) {
    private val samples = ArrayDeque<StagePoseSample>(capacity)

    @Synchronized
    fun record(sample: StagePoseSample) {
        if (samples.size >= capacity) {
            samples.removeFirst()
        }
        samples.addLast(sample)
    }

    @Synchronized
    fun latest(): StagePoseSample? = samples.lastOrNull()

    /**
     * Returns the interpolated Stage pose at [captureTimestampNs] (monotonic nanoseconds).
     */
    @Synchronized
    fun atCapture(captureTimestampNs: Long): StagePoseSample? {
        if (samples.isEmpty()) return null
        val first = samples.first()
        val last = samples.last()
        if (captureTimestampNs <= first.timestampNs) return first
        if (captureTimestampNs >= last.timestampNs) return last

        var prev = first
        for (i in 1 until samples.size) {
            val cur = samples[i]
            if (cur.timestampNs >= captureTimestampNs) {
                val span = (cur.timestampNs - prev.timestampNs).coerceAtLeast(1L)
                val t = ((captureTimestampNs - prev.timestampNs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                val pos = Vector3(
                    prev.position.x + (cur.position.x - prev.position.x) * t,
                    prev.position.y + (cur.position.y - prev.position.y) * t,
                    prev.position.z + (cur.position.z - prev.position.z) * t,
                )
                val rot = Quat.slerp(prev.rotation, cur.rotation, t)
                val yaw = prev.yawDeg + shortestAngleDeltaDeg(prev.yawDeg, cur.yawDeg) * t
                val pitch = prev.pitchDeg + (cur.pitchDeg - prev.pitchDeg) * t
                return StagePoseSample(
                    timestampNs = captureTimestampNs,
                    position = pos,
                    rotation = rot,
                    yawDeg = yaw,
                    pitchDeg = pitch,
                )
            }
            prev = cur
        }
        return last
    }

    @Synchronized
    fun clear() {
        samples.clear()
    }

    private fun shortestAngleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
        var delta = (toDeg - fromDeg) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return delta
    }
}

/**
 * 1D One-Euro adaptive low-pass filter (Casiez et al., CHI 2012):
 * eliminates high-frequency stationary jitter while preserving responsive head/speaker tracking.
 */
class OneEuroFilter1D(
    private val minCutoffHz: Float = 1.1f,
    private val beta: Float = 0.35f,
    private val dCutoffHz: Float = 1.0f,
) {
    private var hasPrev = false
    private var prevValue = 0f
    private var prevDeriv = 0f
    private var prevTimeMs = 0L

    private fun alpha(cutoffHz: Float, dtSec: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz)
        return 1f / (1f + tau / dtSec.coerceAtLeast(1e-4f))
    }

    fun filter(value: Float, timestampMs: Long): Float {
        if (!hasPrev) {
            hasPrev = true
            prevValue = value
            prevDeriv = 0f
            prevTimeMs = timestampMs
            return value
        }
        val dtSec = ((timestampMs - prevTimeMs).coerceAtLeast(4L) / 1000f)
        val rawDeriv = (value - prevValue) / dtSec
        val aD = alpha(dCutoffHz, dtSec)
        val smoothedDeriv = aD * rawDeriv + (1f - aD) * prevDeriv

        val cutoff = minCutoffHz + beta * abs(smoothedDeriv)
        val aX = alpha(cutoff, dtSec)
        val filtered = aX * value + (1f - aX) * prevValue

        prevValue = filtered
        prevDeriv = smoothedDeriv
        prevTimeMs = timestampMs
        return filtered
    }

    fun reset() {
        hasPrev = false
        prevValue = 0f
        prevDeriv = 0f
        prevTimeMs = 0L
    }
}

/**
 * 3D One-Euro filter with a strict 2cm deadzone (`0.02f` m) so anchored speaker captions
 * remain rock-steady in MR without micro-shimmer.
 */
class OneEuroFilter3D(
    private val deadzoneMeters: Float = SpatialAnchorEngine.DEFAULT_DEADZONE_M,
    minCutoffHz: Float = 1.1f,
    beta: Float = 0.35f,
) {
    private val fx = OneEuroFilter1D(minCutoffHz, beta)
    private val fy = OneEuroFilter1D(minCutoffHz, beta)
    private val fz = OneEuroFilter1D(minCutoffHz, beta)
    private var locked: Triple<Float, Float, Float>? = null

    fun filter(target: Triple<Float, Float, Float>, timestampMs: Long): Triple<Float, Float, Float> {
        val prev = locked
        if (prev != null) {
            val dx = target.first - prev.first
            val dy = target.second - prev.second
            val dz = target.third - prev.third
            val dist = hypot(hypot(dx.toDouble(), dy.toDouble()), dz.toDouble()).toFloat()
            if (dist < deadzoneMeters) {
                return prev
            }
        }
        val next = Triple(
            fx.filter(target.first, timestampMs),
            fy.filter(target.second, timestampMs),
            fz.filter(target.third, timestampMs),
        )
        locked = next
        return next
    }

    fun reset() {
        fx.reset()
        fy.reset()
        fz.reset()
        locked = null
    }
}

/**
 * Audio-visual Speaker-to-Face correlator locking `SpeakerID <-> FaceTrackID`
 * by computing temporal cross-correlation between each face's lip-motion `jawOpen` energy
 * and the on-device VAD energy timeline.
 */
class LipMotionVadCorrelator(
    private val windowMs: Long = 1800L,
    private val lockThreshold: Float = 0.55f,
    private val maxExposureSkewMs: Long = 160L,
) {
    private data class EnergySample(val timestampMs: Long, val energy: Float)
    private data class VadSample(val timestampMs: Long, val energy: Float, val speakerId: String)
    private data class TrackLock(val faceTrackId: String, val score: Float, val lockedAtMs: Long)

    private val jawSeriesByTrack = mutableMapOf<String, ArrayDeque<EnergySample>>()
    private val vadSeries = ArrayDeque<VadSample>()
    private val speakerLocks = mutableMapOf<String, TrackLock>()

    @Synchronized
    fun recordJawOpen(faceTrackId: String, jawOpenEnergy: Float, timestampMs: Long) {
        val deque = jawSeriesByTrack.getOrPut(faceTrackId) { ArrayDeque() }
        deque.addLast(EnergySample(timestampMs, jawOpenEnergy.coerceIn(0f, 1f)))
        val cutoff = timestampMs - windowMs
        while (deque.isNotEmpty() && deque.first().timestampMs < cutoff) {
            deque.removeFirst()
        }
    }

    @Synchronized
    fun recordVad(telemetry: VadTelemetry) {
        val spk = telemetry.activeSpeakerId ?: return
        val ts = if (telemetry.timestampMs > 0L) telemetry.timestampMs else System.currentTimeMillis()
        vadSeries.addLast(VadSample(ts, telemetry.energy.coerceIn(0f, 1f), spk))
        val cutoff = ts - windowMs
        while (vadSeries.isNotEmpty() && vadSeries.first().timestampMs < cutoff) {
            vadSeries.removeFirst()
        }
    }

    @Synchronized
    fun resolveLockedFaceTrack(speakerId: String, nowMs: Long = System.currentTimeMillis()): String? {
        val (bestTrack, bestScore) = bestTrackForSpeaker(speakerId)
        if (bestTrack != null && bestScore >= lockThreshold) {
            speakerLocks[speakerId] = TrackLock(bestTrack, bestScore, nowMs)
            return bestTrack
        }
        return speakerLocks[speakerId]?.faceTrackId
    }

    /**
     * T02 — resolves face-track locks for EVERY active speaker in one camera frame with
     * mutual exclusion: a single face track can only be assigned to one speaker and vice versa.
     * Candidate (speaker, track) correlations are assigned greedily highest-score-first;
     * speakers without a fresh strong match keep their previous stable lock when its track is
     * still free. Returns speakerId -> faceTrackId for the mappings that should drive cards.
     */
    @Synchronized
    fun resolveAllLockedFaceTracks(
        speakerIds: Collection<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, String> {
        data class Candidate(val speakerId: String, val faceTrackId: String, val score: Float)

        val candidates = ArrayList<Candidate>()
        val stableFallback = LinkedHashMap<String, String>()
        for (speakerId in speakerIds.distinct()) {
            val (bestTrack, bestScore) = bestTrackForSpeaker(speakerId)
            if (bestTrack != null && bestScore >= lockThreshold) {
                candidates.add(Candidate(speakerId, bestTrack, bestScore))
            } else {
                speakerLocks[speakerId]?.faceTrackId?.let { stableFallback[speakerId] = it }
            }
        }

        val assignedSpeakers = HashSet<String>()
        val assignedTracks = HashSet<String>()
        val result = LinkedHashMap<String, String>()
        candidates.sortedByDescending { it.score }.forEach { candidate ->
            if (candidate.speakerId !in assignedSpeakers && candidate.faceTrackId !in assignedTracks) {
                assignedSpeakers.add(candidate.speakerId)
                assignedTracks.add(candidate.faceTrackId)
                result[candidate.speakerId] = candidate.faceTrackId
                speakerLocks[candidate.speakerId] = TrackLock(candidate.faceTrackId, candidate.score, nowMs)
            }
        }
        // Keep previously locked speakers stable when they lost the greedy assignment only because
        // their best face was taken by a stronger match; never reuse an already assigned track.
        for ((speakerId, trackId) in stableFallback) {
            if (speakerId !in result && trackId !in assignedTracks && trackId !in result.values) {
                result[speakerId] = trackId
                assignedTracks.add(trackId)
            }
        }
        return result
    }

    private fun bestTrackForSpeaker(speakerId: String): Pair<String?, Float> {
        val speakerVad = vadSeries.filter { it.speakerId == speakerId }
        if (speakerVad.size < 3) {
            val lock = speakerLocks[speakerId]
            return if (lock != null) lock.faceTrackId to lock.score else null to -1f
        }
        var bestTrack: String? = null
        var bestScore = -1f
        for ((trackId, jawSeries) in jawSeriesByTrack) {
            if (jawSeries.size < 3) continue
            val score = temporalCorrelation(speakerVad, jawSeries)
            if (score > bestScore) {
                bestScore = score
                bestTrack = trackId
            }
        }
        return bestTrack to bestScore
    }

    private fun temporalCorrelation(vad: List<VadSample>, jaw: ArrayDeque<EnergySample>): Float {
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (v in vad) {
            var nearest: EnergySample? = null
            var bestDt = maxExposureSkewMs
            for (j in jaw) {
                val dt = abs(j.timestampMs - v.timestampMs)
                if (dt <= bestDt) {
                    bestDt = dt
                    nearest = j
                }
            }
            if (nearest != null) {
                dot += v.energy * nearest.energy
                normA += v.energy * v.energy
                normB += nearest.energy * nearest.energy
            }
        }
        val denom = sqrt((normA * normB).toDouble()).toFloat()
        return if (denom > 1e-5f) dot / denom else 0f
    }

    @Synchronized
    fun reset() {
        jawSeriesByTrack.clear()
        vadSeries.clear()
        speakerLocks.clear()
    }
}

/**
 * Production 3D spatial anchor kinematics for HoloVoice XR speaker-anchored MR subtitles:
 * - Cranium-derived upper-chest offset (`y - 0.32m`, NEVER chin landmark 152 so cards never bounce!)
 * - Adaptive 3D One-Euro filter + 2cm deadzone (`0.02m`) with yaw-only billboarding
 * - Exposure-time `StagePoseHistory.atCapture()` registration + lip-motion `jawOpen` <-> VAD correlation
 * - Always-ready fallbacks: Gaze-Pin `WorldAnchor`, Radial Seat Map (9/10/12/2/3 o'clock), and Peripheral HUD + Off-FoV chevrons
 */
class SpatialAnchorEngine(
    private val deadbandMeters: Float = DEFAULT_DEADZONE_M,
    private val halfFovDeg: Float = DEFAULT_HALF_FOV_DEG,
    private val verticalCaptionOffsetM: Float = CRANIUM_UPPER_CHEST_OFFSET_Y_M,
    val poseHistory: StagePoseHistory = StagePoseHistory(),
    val lipVadCorrelator: LipMotionVadCorrelator = LipMotionVadCorrelator(),
) {
    companion object {
        const val DEFAULT_DEADZONE_M = 0.02f
        const val DEFAULT_HALF_FOV_DEG = 32f
        const val CRANIUM_UPPER_CHEST_OFFSET_Y_M = -0.32f
    }

    private val filters = mutableMapOf<String, OneEuroFilter3D>()
    private var virtualClockMs = 1_000L

    /**
     * Converts spherical room coordinates into yaw-only billboard Cartesian coordinates
     * with the cranium-derived upper-chest vertical offset (`y - 0.32m`).
     */
    fun sphericalToBillboardPosition(
        azimuthDeg: Float,
        elevationDeg: Float,
        distanceM: Float,
    ): Triple<Float, Float, Float> {
        val azRad = Math.toRadians(azimuthDeg.toDouble())
        val elRad = Math.toRadians(elevationDeg.toDouble())
        val d = distanceM.coerceIn(0.8f, 4.5f).toDouble()
        val horizontal = d * cos(elRad)
        val x = (horizontal * sin(azRad)).toFloat()
        val y = (d * sin(elRad)).toFloat() + verticalCaptionOffsetM
        val z = (-horizontal * cos(azRad)).toFloat()
        return Triple(x, y, z)
    }

    /**
     * Applies 2cm deadzone + 3D One-Euro adaptive filtering for a speaker's anchor.
     */
    fun smoothAnchorPosition(
        speakerId: String,
        target: Triple<Float, Float, Float>,
        timestampMs: Long = nextClockMs(),
    ): Triple<Float, Float, Float> {
        val filter = filters.getOrPut(speakerId) { OneEuroFilter3D(deadzoneMeters = deadbandMeters) }
        return filter.filter(target, timestampMs)
    }

    private fun nextClockMs(): Long {
        virtualClockMs += 16L
        return virtualClockMs
    }

    /**
     * Projects a speaker anchor into the user's current horizontal FOV and determines
     * whether a peripheral edge arrow chevron is needed (`|deltaAzimuth| >= 32 degrees`).
     */
    fun projectSpeaker(speaker: SpeakerProfile, viewerYawDeg: Float, viewerPitchDeg: Float = 0f): SpeakerProjection {
        val relativeAz = normalizeAngleDeg(speaker.anchor.azimuthDeg - viewerYawDeg)
        val visibility = when {
            relativeAz <= -halfFovDeg -> FovVisibility.OFF_FOV_LEFT
            relativeAz >= halfFovDeg -> FovVisibility.OFF_FOV_RIGHT
            else -> FovVisibility.IN_FOV
        }
        val targetPos = sphericalToBillboardPosition(
            azimuthDeg = speaker.anchor.azimuthDeg,
            elevationDeg = speaker.anchor.elevationDeg,
            distanceM = speaker.anchor.distanceM,
        )
        val smoothed = smoothAnchorPosition(speaker.id, targetPos)
        val normX = (0.5f + (relativeAz / (halfFovDeg * 2f))).coerceIn(0.06f, 0.94f)
        val normY = (0.52f - ((speaker.anchor.elevationDeg - viewerPitchDeg) / 60f)).coerceIn(0.18f, 0.78f)
        return SpeakerProjection(
            speakerId = speaker.id,
            relativeAzimuthDeg = relativeAz,
            normalizedX = normX,
            normalizedY = normY,
            visibility = visibility,
            distanceM = speaker.anchor.distanceM,
            smoothedX = smoothed.first,
            smoothedY = smoothed.second,
            smoothedZ = smoothed.third,
        )
    }

    /**
     * Creates a Gaze-Pin `WorldAnchor` at the user's live gaze / controller ray.
     */
    fun pinAtGaze(
        headYawDeg: Float,
        headPitchDeg: Float,
        distanceM: Float = 1.65f,
        worldAnchorUuid: String? = null,
    ): SpatialAnchor3D {
        val clampedDist = distanceM.coerceIn(1.0f, 3.5f)
        val (x, y, z) = sphericalToBillboardPosition(headYawDeg, headPitchDeg, clampedDist)
        return SpatialAnchor3D(
            azimuthDeg = normalizeAngleDeg(headYawDeg),
            elevationDeg = headPitchDeg.coerceIn(-25f, 20f),
            distanceM = clampedDist,
            pinned = true,
            x = x,
            y = y,
            z = z,
            worldAnchorUuid = worldAnchorUuid,
            anchorSource = AnchoringMode.GAZE_PIN.wireId,
        )
    }

    /**
     * Assigns a speaker to a circular meeting seat preset (9 / 10 / 12 / 2 / 3 o'clock).
     */
    fun anchorFromRadialSeat(preset: RadialSeatPreset, viewerYawDeg: Float = 0f): SpatialAnchor3D {
        val worldAz = normalizeAngleDeg(viewerYawDeg + preset.azimuthDeg)
        val (x, y, z) = sphericalToBillboardPosition(worldAz, preset.elevationDeg, preset.distanceM)
        return SpatialAnchor3D(
            azimuthDeg = worldAz,
            elevationDeg = preset.elevationDeg,
            distanceM = preset.distanceM,
            pinned = true,
            x = x,
            y = y,
            z = z,
            anchorSource = AnchoringMode.RADIAL_SEAT_MAP.wireId,
        )
    }

    /**
     * Computes a rock-steady upper-chest 3D anchor derived strictly from cranium landmarks
     * registered against `StagePoseHistory.atCapture(captureTimestampNs)` and smoothed via
     * One-Euro + 2cm deadzone. NEVER depends on chin landmark 152.
     */
    fun anchorFromCraniumTrack(
        speakerId: String,
        track: CraniumFaceTrack,
        fallbackViewerYawDeg: Float = 0f,
        fallbackViewerPitchDeg: Float = 0f,
        cameraHorizontalFovDeg: Float = 86f,
        cameraVerticalFovDeg: Float = 62f,
    ): SpatialAnchor3D {
        val poseAtCapture = poseHistory.atCapture(track.captureTimestampNs)
        val refYaw = poseAtCapture?.yawDeg ?: fallbackViewerYawDeg
        val refPitch = poseAtCapture?.pitchDeg ?: fallbackViewerPitchDeg

        val offsetAz = (track.craniumNormX - 0.5f) * cameraHorizontalFovDeg
        val offsetEl = (0.5f - track.craniumNormY) * cameraVerticalFovDeg
        val estimatedDistance = (0.215f / track.craniumWidthNorm.coerceAtLeast(0.05f)).coerceIn(0.95f, 3.6f)

        val worldAz = normalizeAngleDeg(refYaw + offsetAz)
        val worldEl = (refPitch + offsetEl).coerceIn(-22f, 22f)
        val rawPos = sphericalToBillboardPosition(worldAz, worldEl, estimatedDistance)
        val timestampMs = (track.captureTimestampNs / 1_000_000L).takeIf { it > 0L } ?: nextClockMs()
        val smoothed = smoothAnchorPosition(speakerId, rawPos, timestampMs)

        return SpatialAnchor3D(
            azimuthDeg = worldAz,
            elevationDeg = worldEl,
            distanceM = estimatedDistance,
            pinned = false,
            x = smoothed.first,
            y = smoothed.second,
            z = smoothed.third,
            anchorSource = AnchoringMode.AUTO_FACE_STAGE.wireId,
            faceTrackId = track.faceTrackId,
        )
    }

    /**
     * Maps a normalized face bounding box into cranium-derived upper-chest pose
     * (uses upper 35% of box = eye/forehead cranium region, ignoring bottom jaw edge).
     */
    fun anchorFromFaceBox(
        faceBox: NormalizedFaceBox,
        viewerYawDeg: Float,
        cameraHorizontalFovDeg: Float = 86f,
        cameraVerticalFovDeg: Float = 62f,
    ): SpatialAnchor3D {
        val craniumY = (faceBox.top + faceBox.height * 0.35f).coerceIn(0.05f, 0.90f)
        val offsetAz = (faceBox.centerX - 0.5f) * cameraHorizontalFovDeg
        val offsetEl = (0.5f - craniumY) * cameraVerticalFovDeg
        val estimatedDistance = (0.33f / faceBox.height).coerceIn(1.0f, 3.4f)
        val worldAz = normalizeAngleDeg(viewerYawDeg + offsetAz)
        val (x, y, z) = sphericalToBillboardPosition(worldAz, offsetEl, estimatedDistance)
        return SpatialAnchor3D(
            azimuthDeg = worldAz,
            elevationDeg = offsetEl,
            distanceM = estimatedDistance,
            pinned = false,
            x = x,
            y = y,
            z = z,
            anchorSource = AnchoringMode.AUTO_FACE_STAGE.wireId,
        )
    }

    fun normalizeAngleDeg(angleDeg: Float): Float {
        var a = angleDeg % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return if (abs(a) < 1e-4f) 0f else a
    }

    fun resetSmoothing() {
        filters.clear()
        poseHistory.clear()
        lipVadCorrelator.reset()
    }
}

/**
 * Yaw-only quaternion decomposition utility for PICO 6DoF HMD/Eye/Controller poses.
 */
object SpatialPoseMath {
    fun extractYawPitchDeg(rotation: Quat): Pair<Float, Float> {
        val forward = rotation.rotateVector(Vector3(0f, 0f, -1f))
        val horiz = hypot(forward.x.toDouble(), (-forward.z).toDouble()).toFloat().coerceAtLeast(1e-5f)
        val yawRad = atan2(forward.x.toDouble(), (-forward.z).toDouble())
        val pitchRad = atan2(forward.y.toDouble(), horiz.toDouble())
        return Math.toDegrees(yawRad).toFloat() to Math.toDegrees(pitchRad).toFloat()
    }
}

/**
 * Typed PICO OS 6 SensePack `WorldTrackingManager` adapter.
 * Persists and removes native `WorldAnchor` entities cleanly in Full Space and falls back safely in Shared Space.
 */
object PicoWorldAnchorBridge {
    suspend fun tryCreateWorldAnchor(
        speakerId: String,
        anchor: SpatialAnchor3D,
    ): String? = runCatching {
        val position = Vector3(anchor.x, anchor.y, anchor.z)
        // Yaw-only billboard facing user (+Z toward viewer, zero pitch/roll tilt)
        val yawRad = Math.toRadians(anchor.azimuthDeg.toDouble()).toFloat()
        val rotation = EulerAngles(0f, yawRad, 0f)
        when (val result = WorldTrackingManager.createAnchor(position, rotation, "holovoice_speaker_$speakerId")) {
            is WorldTrackingResult.Success<WorldAnchor> -> result.data?.anchorUUID?.toString()
            else -> null
        }
    }.getOrNull()

    suspend fun tryRemoveWorldAnchor(anchorUuid: String?): Boolean {
        if (anchorUuid.isNullOrBlank()) return false
        return runCatching {
            val uuid = UUID.fromString(anchorUuid)
            WorldTrackingManager.removeAnchor(uuid) is WorldTrackingResult.Success<*>
        }.getOrDefault(false)
    }
}
