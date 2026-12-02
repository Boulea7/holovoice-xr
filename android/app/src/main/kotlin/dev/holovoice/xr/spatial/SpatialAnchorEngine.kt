package dev.holovoice.xr.spatial

import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.world.WorldTrackingManager
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pure-Kotlin 3D spatial anchor kinematics for per-speaker MR caption pills:
 * - Yaw-only billboard placement positioned cleanly under the speaker's chin/chest (y - 0.35m)
 * - EMA smoothing (alpha = 0.15) with 8cm deadband to eliminate jitter at 72-90 Hz
 * - Peripheral off-FOV chevron indicator when |relativeAzimuth| >= 32 degrees
 * - 1-pinch gaze pinning + optional Camera2 normalized face-box projection hook
 */
class SpatialAnchorEngine(
    private val emaAlpha: Float = DEFAULT_EMA_ALPHA,
    private val deadbandMeters: Float = DEFAULT_DEADBAND_M,
    private val halfFovDeg: Float = DEFAULT_HALF_FOV_DEG,
    private val verticalCaptionOffsetM: Float = CHIN_OFFSET_Y_M,
) {
    companion object {
        const val DEFAULT_EMA_ALPHA = 0.15f
        const val DEFAULT_DEADBAND_M = 0.08f
        const val DEFAULT_HALF_FOV_DEG = 32f
        const val CHIN_OFFSET_Y_M = -0.35f
    }

    private val smoothedCoords = mutableMapOf<String, Triple<Float, Float, Float>>()

    /**
     * Converts spherical room coordinates into yaw-only billboard Cartesian coordinates
     * with the y - 0.35m under-speaker caption offset.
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
     * Applies 8cm deadband + EMA (alpha = 0.15) position smoothing for a speaker's anchor.
     */
    fun smoothAnchorPosition(speakerId: String, target: Triple<Float, Float, Float>): Triple<Float, Float, Float> {
        val prev = smoothedCoords[speakerId]
        if (prev == null) {
            smoothedCoords[speakerId] = target
            return target
        }
        val dx = target.first - prev.first
        val dy = target.second - prev.second
        val dz = target.third - prev.third
        val dist = hypot(hypot(dx.toDouble(), dy.toDouble()), dz.toDouble()).toFloat()
        if (dist < deadbandMeters) {
            return prev
        }
        val next = Triple(
            prev.first + emaAlpha * dx,
            prev.second + emaAlpha * dy,
            prev.third + emaAlpha * dz,
        )
        smoothedCoords[speakerId] = next
        return next
    }

    /**
     * Projects a speaker anchor into the user's current horizontal FOV and determines
     * whether a peripheral edge arrow chevron is needed (|deltaAzimuth| >= 32 degrees).
     */
    fun projectSpeaker(speaker: SpeakerProfile, viewerYawDeg: Float): SpeakerProjection {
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
        val normY = (0.52f - (speaker.anchor.elevationDeg / 60f)).coerceIn(0.18f, 0.78f)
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
     * Creates a pinned anchor at the user's current gaze ray (1-pinch gaze-pin interaction).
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
        )
    }

    /**
     * Optional Camera2 face bounding-box anchor mapper: places caption pill directly beneath
     * the detected face's chin (bottom edge + offset) in spherical + Cartesian room coordinates.
     */
    fun anchorFromFaceBox(
        faceBox: NormalizedFaceBox,
        viewerYawDeg: Float,
        cameraHorizontalFovDeg: Float = 86f,
        cameraVerticalFovDeg: Float = 62f,
    ): SpatialAnchor3D {
        val offsetAz = (faceBox.centerX - 0.5f) * cameraHorizontalFovDeg
        val chinY = (faceBox.bottom + 0.08f).coerceAtMost(0.95f)
        val offsetEl = (0.5f - chinY) * cameraVerticalFovDeg
        // Estimate distance inversely from normalized face height (~0.20 height ~= 1.65m)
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
        )
    }

    fun normalizeAngleDeg(angleDeg: Float): Float {
        var a = angleDeg % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return if (abs(a) < 1e-4f) 0f else a
    }

    fun resetSmoothing() {
        smoothedCoords.clear()
    }
}

/**
 * Safe PICO OS 6 SensePack `WorldTrackingManager` adapter.
 * Persists a native `WorldAnchor` in Full Space and falls back cleanly on Emulator / Shared Space.
 */
object PicoWorldAnchorBridge {
    suspend fun tryCreateWorldAnchor(
        speakerId: String,
        anchor: SpatialAnchor3D,
    ): String? = runCatching {
        val position = Vector3(anchor.x, anchor.y, anchor.z)
        // Yaw-only billboard facing user (+Z toward viewer)
        val yawRad = Math.toRadians(anchor.azimuthDeg.toDouble()).toFloat()
        val rotation = EulerAngles(0f, yawRad, 0f)
        val result = WorldTrackingManager.createAnchor(
            position = position,
            rotation = rotation,
            name = "holovoice_speaker_$speakerId",
        )
        // Extract UUID reflectively-safe via toString / property lookup without crashing on emulator stubs
        val anchorProp = result::class.java.methods.firstOrNull { it.name == "getData" || it.name == "getValue" }
        val worldAnchor = anchorProp?.invoke(result)
        val uuidMethod = worldAnchor?.javaClass?.methods?.firstOrNull { it.name == "getAnchorUUID" }
        uuidMethod?.invoke(worldAnchor)?.toString()
    }.getOrNull()
}
