package dev.holovoice.xr.spatial

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.controller.ControllerActionData
import com.pico.spatial.tracking.controller.ControllerTrackingData
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.eye.EyeTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

enum class FaceTrackingSensorState {
    IDLE,
    CAMERA_PERMISSION_REQUIRED,
    ACTIVE_STAGE,
    SHARED_SPACE_FALLBACK,
}

data class LiveSpatialPoseState(
    val hmdYawDeg: Float = 0f,
    val hmdPitchDeg: Float = 0f,
    val hmdTracked: Boolean = false,
    val gazeYawDeg: Float = 0f,
    val gazePitchDeg: Float = 0f,
    val eyeTracked: Boolean = false,
    val controllerAimYawDeg: Float? = null,
    val controllerAimPitchDeg: Float? = null,
    val controllerConnected: Boolean = false,
    val faceSensorState: FaceTrackingSensorState = FaceTrackingSensorState.IDLE,
    val activeFaceCount: Int = 0,
) {
    /**
     * Best available real pointing ray for 1-pinch / trigger Gaze-Pin anchoring:
     * Eye Gaze -> 6DoF Controller Aim Ray -> HMD Forward Ray.
     */
    val preferredPinYawDeg: Float
        get() = when {
            eyeTracked -> gazeYawDeg
            controllerAimYawDeg != null -> controllerAimYawDeg
            else -> hmdYawDeg
        }

    val preferredPinPitchDeg: Float
        get() = when {
            eyeTracked -> gazePitchDeg
            controllerAimPitchDeg != null -> controllerAimPitchDeg
            else -> hmdPitchDeg
        }
}

sealed interface ControllerPinEvent {
    data class TriggerPin(val yawDeg: Float, val pitchDeg: Float) : ControllerPinEvent
    data object BackDismiss : ControllerPinEvent
}

/**
 * Live PICO OS 6 hardware perception & tracking bridge:
 * - Real `HMDTrackingProvider` feeding [StagePoseHistory] at frame rate for `atCapture()` registration
 * - Real `EyeTrackingProvider` for Gaze-Pin `WorldAnchor` placement
 * - Real `ControllerTrackingProvider` for 6DoF ray-pin (Trigger) and Y/B modal dismiss
 * - Honest Camera2 / SpatialML sensor capability check (never fabricates fake faces or sine waves!)
 */
class PicoSpatialTrackingBridge(
    private val poseHistory: StagePoseHistory,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _poseState = MutableStateFlow(LiveSpatialPoseState())
    val poseState: StateFlow<LiveSpatialPoseState> = _poseState.asStateFlow()

    private val _controllerEvents = MutableSharedFlow<ControllerPinEvent>(extraBufferCapacity = 8)
    val controllerEvents: SharedFlow<ControllerPinEvent> = _controllerEvents.asSharedFlow()

    private var hmdProvider: HMDTrackingProvider? = null
    private var eyeProvider: EyeTrackingProvider? = null
    private var controllerProvider: ControllerTrackingProvider? = null
    private var hmdJob: Job? = null
    private var eyeJob: Job? = null
    private var controllerJob: Job? = null
    private var started = false
    private var lastTriggerPressed = false
    private var lastBackButtonPressed = false

    private val controllerActionListener =
        object : com.pico.spatial.tracking.controller.ControllerTrackingProvider.ControllerActionListener {
            override fun onControllerAction(data: ControllerActionData) {
                val triggerNow = data.right.triggerPressed || data.left.triggerPressed
                if (triggerNow && !lastTriggerPressed) {
                    val cur = _poseState.value
                    _controllerEvents.tryEmit(
                        ControllerPinEvent.TriggerPin(
                            yawDeg = cur.preferredPinYawDeg,
                            pitchDeg = cur.preferredPinPitchDeg,
                        ),
                    )
                }
                lastTriggerPressed = triggerNow

                val backNow = data.right.bButtonPressed || data.left.yButtonPressed
                if (backNow && !lastBackButtonPressed) {
                    _controllerEvents.tryEmit(ControllerPinEvent.BackDismiss)
                }
                lastBackButtonPressed = backNow
            }
        }

    fun start(
        context: Context,
        onHeadPose: (yawDeg: Float, pitchDeg: Float) -> Unit,
    ) {
        if (started) {
            refreshCameraSensorCapability(context)
            return
        }
        started = true
        refreshCameraSensorCapability(context)
        startHmdTracking(onHeadPose)
        startEyeTracking()
        startControllerTracking()
    }

    fun refreshCameraSensorCapability(context: Context) {
        val camGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED

        if (!camGranted) {
            _poseState.value = _poseState.value.copy(
                faceSensorState = FaceTrackingSensorState.CAMERA_PERMISSION_REQUIRED,
                activeFaceCount = 0,
            )
            return
        }

        val hasCameraHardware = runCatching {
            val mgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            mgr?.cameraIdList?.any { id ->
                val chars = mgr.getCameraCharacteristics(id)
                val modes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
                modes != null && modes.any { it != CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_OFF }
            } == true
        }.getOrDefault(false)

        val hasSpatialMlRuntime = runCatching {
            Class.forName("com.pico.spatial.sense.world.WorldTrackingManager")
            true
        }.getOrDefault(false)

        _poseState.value = _poseState.value.copy(
            faceSensorState = if (hasCameraHardware || hasSpatialMlRuntime) {
                FaceTrackingSensorState.ACTIVE_STAGE
            } else {
                FaceTrackingSensorState.SHARED_SPACE_FALLBACK
            },
        )
    }

    private fun startHmdTracking(onHeadPose: (Float, Float) -> Unit) {
        runCatching {
            val provider = HMDTrackingProvider()
            provider.start()
            hmdProvider = provider
            hmdJob = scope.launch {
                provider.dataFlow.collectLatest { data ->
                    val pose = data.hmdPose
                    val (yaw, pitch) = SpatialPoseMath.extractYawPitchDeg(pose.rotation)
                    val sample = StagePoseSample(
                        timestampNs = SystemClock.elapsedRealtimeNanos(),
                        position = pose.position,
                        rotation = pose.rotation,
                        yawDeg = yaw,
                        pitchDeg = pitch,
                    )
                    poseHistory.record(sample)
                    _poseState.value = _poseState.value.copy(
                        hmdYawDeg = yaw,
                        hmdPitchDeg = pitch,
                        hmdTracked = true,
                    )
                    onHeadPose(yaw, pitch)
                }
            }
        }
    }

    private fun startEyeTracking() {
        runCatching {
            val provider = EyeTrackingProvider()
            provider.start()
            eyeProvider = provider
            eyeJob = scope.launch {
                provider.dataFlow.collectLatest { data ->
                    val (yaw, pitch) = SpatialPoseMath.extractYawPitchDeg(data.eyePose.rotation)
                    _poseState.value = _poseState.value.copy(
                        gazeYawDeg = yaw,
                        gazePitchDeg = pitch,
                        eyeTracked = true,
                    )
                }
            }
        }
    }

    private fun startControllerTracking() {
        runCatching {
            val provider = ControllerTrackingProvider()
            provider.start()
            provider.addControllerActionListener(controllerActionListener)
            controllerProvider = provider
            controllerJob = scope.launch {
                provider.dataFlow.collectLatest { data: ControllerTrackingData ->
                    val activePose = data.right?.takeIf { it.position != Vector3.ZERO || it.rotation != Quat.identity() }
                        ?: data.left?.takeIf { it.position != Vector3.ZERO || it.rotation != Quat.identity() }
                    if (activePose != null) {
                        val (yaw, pitch) = SpatialPoseMath.extractYawPitchDeg(activePose.rotation)
                        _poseState.value = _poseState.value.copy(
                            controllerAimYawDeg = yaw,
                            controllerAimPitchDeg = pitch,
                            controllerConnected = true,
                        )
                    }
                }
            }
        }
    }

    fun stop() {
        started = false
        hmdJob?.cancel()
        eyeJob?.cancel()
        controllerJob?.cancel()
        runCatching { hmdProvider?.stop() }
        runCatching { eyeProvider?.stop() }
        runCatching {
            controllerProvider?.removeControllerActionListener(controllerActionListener)
            controllerProvider?.stop()
        }
        hmdProvider = null
        eyeProvider = null
        controllerProvider = null
    }
}
