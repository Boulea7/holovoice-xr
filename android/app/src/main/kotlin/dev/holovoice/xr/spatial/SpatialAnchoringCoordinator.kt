package dev.holovoice.xr.spatial

import android.content.Context
import dev.holovoice.xr.state.HoloVoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * UI-layer spatial orchestrator connecting PICO OS 6 hardware perception (`HMDTrackingProvider`,
 * `EyeTrackingProvider`, `ControllerTrackingProvider`, and Camera2 cranium face tracking)
 * with [SpatialAnchorEngine] (`StagePoseHistory.atCapture()`, One-Euro + 2cm deadzone,
 * `LipMotionVadCorrelator`) and [HoloVoiceController].
 */
class SpatialAnchoringCoordinator(
    val anchorEngine: SpatialAnchorEngine = SpatialAnchorEngine(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val trackingBridge = PicoSpatialTrackingBridge(anchorEngine.poseHistory)
    private val cameraSession = CameraFaceTrackSession()

    private val _anchoringMode = MutableStateFlow(AnchoringMode.AUTO_FACE_STAGE)
    val anchoringMode: StateFlow<AnchoringMode> = _anchoringMode.asStateFlow()

    private val _companionModalOpen = MutableStateFlow(false)
    val companionModalOpen: StateFlow<Boolean> = _companionModalOpen.asStateFlow()

    private val _cameraFaceState = MutableStateFlow(FaceTrackingSensorState.IDLE)
    val cameraFaceState: StateFlow<FaceTrackingSensorState> = _cameraFaceState.asStateFlow()

    private val _detectedFaceCount = MutableStateFlow(0)
    val detectedFaceCount: StateFlow<Int> = _detectedFaceCount.asStateFlow()

    val livePoseState: StateFlow<LiveSpatialPoseState> = trackingBridge.poseState

    private var appContext: Context? = null
    private var started = false
    private var vadJob: Job? = null
    private var controllerEventJob: Job? = null

    fun start(context: Context, controller: HoloVoiceController = HoloVoiceController.shared) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (started) {
            trackingBridge.refreshCameraSensorCapability(appCtx)
            syncCameraSession(appCtx, controller)
            return
        }
        started = true

        trackingBridge.start(appCtx) { yawDeg, pitchDeg ->
            controller.updateHeadPose(yawDeg, pitchDeg)
        }

        vadJob = scope.launch {
            controller.vadTelemetry.collectLatest { telemetry ->
                anchorEngine.lipVadCorrelator.recordVad(telemetry)
            }
        }

        controllerEventJob = scope.launch {
            trackingBridge.controllerEvents.collectLatest { event ->
                when (event) {
                    is ControllerPinEvent.TriggerPin -> {
                        val targetSpeaker = controller.state.value.activeInterlocutors
                            .firstOrNull { it.active }
                            ?: controller.state.value.activeInterlocutors.lastOrNull()
                        if (targetSpeaker != null) {
                            controller.pinSpeakerAtGaze(
                                speakerId = targetSpeaker.id,
                                headYawDeg = event.yawDeg,
                                headPitchDeg = event.pitchDeg,
                            )
                        }
                    }

                    ControllerPinEvent.BackDismiss -> {
                        handleBackDismiss(controller)
                    }
                }
            }
        }

        syncCameraSession(appCtx, controller)
    }

    fun setAnchoringMode(mode: AnchoringMode, controller: HoloVoiceController = HoloVoiceController.shared) {
        _anchoringMode.value = mode
        appContext?.let { syncCameraSession(it, controller) }
    }

    fun onPermissionsChanged(context: Context, cameraGranted: Boolean, controller: HoloVoiceController = HoloVoiceController.shared) {
        val appCtx = context.applicationContext
        appContext = appCtx
        trackingBridge.refreshCameraSensorCapability(appCtx)
        if (!cameraGranted) {
            cameraSession.stop()
            _cameraFaceState.value = FaceTrackingSensorState.CAMERA_PERMISSION_REQUIRED
            _detectedFaceCount.value = 0
        } else {
            syncCameraSession(appCtx, controller)
        }
    }

    fun openCompanionModal(controller: HoloVoiceController = HoloVoiceController.shared) {
        controller.closeVoiceprintModal()
        controller.closeProviderModal()
        controller.refreshPhoneCompanionPairingUrl()
        _companionModalOpen.value = true
    }

    fun closeCompanionModal() {
        _companionModalOpen.value = false
    }

    /**
     * Dismisses the topmost open modal/sheet/preview on Android Back or Space Controller Y/B button.
     * Returns true if a modal was dismissed (consuming Back), false if already at root surface.
     */
    fun handleBackDismiss(controller: HoloVoiceController = HoloVoiceController.shared): Boolean {
        if (_companionModalOpen.value) {
            _companionModalOpen.value = false
            return true
        }
        val cur = controller.state.value
        if (cur.voiceprintModal.open) {
            controller.closeVoiceprintModal()
            return true
        }
        if (cur.providerModal.open) {
            controller.closeProviderModal()
            return true
        }
        if (cur.optionsOpen) {
            controller.setOptionsOpen(false)
            return true
        }
        if (cur.renameSpeakerId != null) {
            controller.cancelRenameSpeaker()
            return true
        }
        if (cur.exportPreviewFormat != null) {
            controller.closeExportPreview()
            return true
        }
        return false
    }

    fun pinSpeakerAtPreferredRay(speakerId: String, controller: HoloVoiceController = HoloVoiceController.shared) {
        val pose = livePoseState.value
        controller.pinSpeakerAtGaze(
            speakerId = speakerId,
            headYawDeg = pose.preferredPinYawDeg,
            headPitchDeg = pose.preferredPinPitchDeg,
        )
    }

    fun assignRadialSeat(
        speakerId: String,
        preset: RadialSeatPreset,
        controller: HoloVoiceController = HoloVoiceController.shared,
    ) {
        val worldAz = anchorEngine.normalizeAngleDeg(livePoseState.value.hmdYawDeg + preset.azimuthDeg)
        controller.assignSpeakerSeat(
            speakerId = speakerId,
            azimuthDeg = worldAz,
            distanceM = preset.distanceM,
        )
    }

    private fun syncCameraSession(context: Context, controller: HoloVoiceController) {
        if (_anchoringMode.value != AnchoringMode.AUTO_FACE_STAGE) {
            cameraSession.stop()
            _detectedFaceCount.value = 0
            return
        }
        cameraSession.start(
            context = context,
            onTracks = { tracks -> handleFaceTracks(tracks, controller) },
            onStateChanged = { state -> _cameraFaceState.value = state },
        )
    }

    private fun handleFaceTracks(tracks: List<CraniumFaceTrack>, controller: HoloVoiceController) {
        _detectedFaceCount.value = tracks.size
        if (tracks.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        tracks.forEach { track ->
            anchorEngine.lipVadCorrelator.recordJawOpen(
                faceTrackId = track.faceTrackId,
                jawOpenEnergy = track.jawOpenEnergy,
                timestampMs = nowMs,
            )
        }

        val curState = controller.state.value
        val activeInterlocutor = curState.activeInterlocutors.firstOrNull { it.active }
            ?: curState.activeInterlocutors.lastOrNull()
            ?: return

        val matchedTrackId = anchorEngine.lipVadCorrelator.resolveLockedFaceTrack(
            speakerId = activeInterlocutor.id,
            nowMs = nowMs,
        )
        val chosenTrack = tracks.firstOrNull { it.faceTrackId == matchedTrackId }
            ?: tracks.maxByOrNull { it.jawOpenEnergy * 0.6f + it.confidence * 0.4f }
            ?: return

        val anchor = anchorEngine.anchorFromCraniumTrack(
            speakerId = activeInterlocutor.id,
            track = chosenTrack,
            fallbackViewerYawDeg = curState.viewerYawDeg,
            fallbackViewerPitchDeg = curState.viewerPitchDeg,
        )
        controller.applyTrackedFaceAnchor(
            speakerId = activeInterlocutor.id,
            anchor = anchor,
            faceTrackId = chosenTrack.faceTrackId,
        )
    }

    companion object {
        val shared: SpatialAnchoringCoordinator by lazy { SpatialAnchoringCoordinator() }
    }
}
