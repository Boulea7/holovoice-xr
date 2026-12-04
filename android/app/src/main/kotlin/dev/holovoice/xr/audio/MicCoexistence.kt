package dev.holovoice.xr.audio

/**
 * T14 — microphone occupancy and coexistence state machine.
 *
 * HoloVoice never plays back the captured microphone (zero self-monitor / no howl path), but the
 * headset microphone can still be preempted by another recorder or an audio-focus interruption
 * (a call, a meeting app, system capture policy). This reducer models the occupancy/focus lifecycle
 * as explicit events so the preemption/recovery transitions are covered by fast JVM tests; the
 * Android [android.media.AudioFocusRequest] gate and the AudioRecord error path feed events in
 * from [dev.holovoice.xr.state.HoloVoiceController]. The mutual-exclusion acquire/release boundary
 * stays [HeadsetMicrophone]; this machine only observes the outcome.
 */
enum class MicOccupancy {
    /** No recorder owned by HoloVoice is active. */
    INACTIVE,

    /** The caption session owns the headset AudioRecord. */
    CAPTIONS,

    /** A voiceprint enrollment-only capture owns the recorder. */
    ENROLLMENT,

    /** The mic is lost to / interrupted by another app or a focus loss. */
    PREEMPTED,
}

enum class MicFocusState {
    NOT_REQUESTED,
    HELD,
    LOSS_TRANSIENT,
    LOSS,
}

/** Compact capsule tone for the main chrome mic status pill. */
enum class MicCapsuleTone { IDLE, LIVE, ENROLLING, WARNING }

data class MicStatus(
    val occupancy: MicOccupancy = MicOccupancy.INACTIVE,
    val focus: MicFocusState = MicFocusState.NOT_REQUESTED,
    /** [dev.holovoice.xr.model.AudioSourceMode.wireId] of the active/last capture. */
    val sourceModeWire: String = "unprocessed",
    val otherRecorderActive: Boolean = false,
    val inputDeviceName: String? = null,
    /** Capture kind to restore after a transient preemption clears. */
    val captureKind: MicOccupancy = MicOccupancy.INACTIVE,
) {
    val isCapturing: Boolean
        get() = occupancy == MicOccupancy.CAPTIONS || occupancy == MicOccupancy.ENROLLMENT

    val warning: Boolean
        get() = occupancy == MicOccupancy.PREEMPTED ||
            focus == MicFocusState.LOSS ||
            focus == MicFocusState.LOSS_TRANSIENT ||
            otherRecorderActive
}

sealed interface MicCoexistenceEvent {
    data class CaptureStarted(
        val enrollmentOnly: Boolean,
        val sourceModeWire: String,
        val inputDeviceName: String? = null,
    ) : MicCoexistenceEvent

    data object CaptureStopped : MicCoexistenceEvent

    data object FocusGranted : MicCoexistenceEvent

    data object FocusLossTransient : MicCoexistenceEvent

    data object FocusLoss : MicCoexistenceEvent

    data object FocusRegained : MicCoexistenceEvent

    /** Result of an [android.media.AudioManager.AudioRecordingCallback] scan (when available). */
    data class OtherRecorderChanged(val active: Boolean) : MicCoexistenceEvent

    /** Controller re-acquired the recorder after a preemption and capture is running again. */
    data object PreemptionRecovered : MicCoexistenceEvent
}

/**
 * Thread-confined reducer (the controller applies events on its main scope). Kept allocation-light
 * and side-effect free so every transition is unit-testable without Android.
 */
class MicCoexistenceMachine(initial: MicStatus = MicStatus()) {
    var status: MicStatus = initial
        private set

    fun reduce(event: MicCoexistenceEvent): MicStatus {
        status = reduce(status, event)
        return status
    }

    companion object {
        fun reduce(state: MicStatus, event: MicCoexistenceEvent): MicStatus = when (event) {
            is MicCoexistenceEvent.CaptureStarted -> {
                val kind = if (event.enrollmentOnly) MicOccupancy.ENROLLMENT else MicOccupancy.CAPTIONS
                state.copy(
                    occupancy = kind,
                    captureKind = kind,
                    focus = MicFocusState.HELD,
                    sourceModeWire = event.sourceModeWire,
                    inputDeviceName = event.inputDeviceName ?: state.inputDeviceName,
                )
            }

            MicCoexistenceEvent.CaptureStopped -> MicStatus(
                sourceModeWire = state.sourceModeWire,
                inputDeviceName = state.inputDeviceName,
                otherRecorderActive = state.otherRecorderActive,
            )

            MicCoexistenceEvent.FocusGranted -> state.copy(focus = MicFocusState.HELD)

            MicCoexistenceEvent.FocusLossTransient -> state.copy(
                focus = MicFocusState.LOSS_TRANSIENT,
                occupancy = if (state.isCapturing) MicOccupancy.PREEMPTED else state.occupancy,
            )

            MicCoexistenceEvent.FocusLoss -> state.copy(
                focus = MicFocusState.LOSS,
                occupancy = if (state.occupancy == MicOccupancy.INACTIVE) state.occupancy else MicOccupancy.PREEMPTED,
            )

            MicCoexistenceEvent.FocusRegained -> restoreAfterPreemption(state, focus = MicFocusState.HELD)

            is MicCoexistenceEvent.OtherRecorderChanged -> {
                val next = state.copy(otherRecorderActive = event.active)
                when {
                    event.active && state.isCapturing -> next.copy(occupancy = MicOccupancy.PREEMPTED)
                    !event.active && state.occupancy == MicOccupancy.PREEMPTED &&
                        state.focus == MicFocusState.HELD -> restoreAfterPreemption(next, MicFocusState.HELD)
                    else -> next
                }
            }

            MicCoexistenceEvent.PreemptionRecovered -> restoreAfterPreemption(state, focus = MicFocusState.HELD)
        }

        private fun restoreAfterPreemption(state: MicStatus, focus: MicFocusState): MicStatus {
            if (state.otherRecorderActive) {
                return state.copy(focus = focus, occupancy = MicOccupancy.PREEMPTED)
            }
            val kind = if (state.captureKind == MicOccupancy.ENROLLMENT) {
                MicOccupancy.ENROLLMENT
            } else if (state.captureKind == MicOccupancy.CAPTIONS) {
                MicOccupancy.CAPTIONS
            } else {
                MicOccupancy.INACTIVE
            }
            return state.copy(focus = focus, occupancy = kind)
        }
    }
}

/** Maps the occupancy status to the capsule visual tone (pure, tested). */
fun micCapsuleTone(status: MicStatus): MicCapsuleTone = when {
    status.warning -> MicCapsuleTone.WARNING
    status.occupancy == MicOccupancy.ENROLLMENT -> MicCapsuleTone.ENROLLING
    status.occupancy == MicOccupancy.CAPTIONS -> MicCapsuleTone.LIVE
    else -> MicCapsuleTone.IDLE
}
