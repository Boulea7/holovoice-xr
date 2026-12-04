package dev.holovoice.xr.state

/**
 * T09 — first-launch three-step guide state machine (pure Kotlin, JVM-testable):
 * 1. Microphone: why captions need the mic, request runtime permission; denial shows the
 *    prominent recovery state (retry / app settings).
 * 2. Camera / face anchoring: optional, explains the purpose and can be skipped; gaze-pin,
 *    radial seats and bottom HUD remain available without it.
 * 3. Ready: model/status note and the single Start captions CTA.
 *
 * Persistence of "guide completed" lives in [OnboardingGuideStore]; this class only models the
 * step/permission transitions so the guide rules are covered by unit tests.
 */
enum class OnboardingStep {
    MICROPHONE,
    CAMERA,
    READY,
}

data class OnboardingGuideState(
    /** Whether the guide overlay is currently shown. */
    val visible: Boolean = false,
    val step: OnboardingStep = OnboardingStep.MICROPHONE,
    val micGranted: Boolean = false,
    val cameraGranted: Boolean = false,
    /** The microphone permission was denied at least once while the guide was active. */
    val micDenied: Boolean = false,
    val cameraSkipped: Boolean = false,
    val completed: Boolean = false,
) {
    /** 1-based step number for the "Step x of 3" indicator. */
    val stepNumber: Int get() = step.ordinal + 1

    val isLastStep: Boolean get() = step == OnboardingStep.READY

    /** Prominent recovery card must be visible for a denied (not granted) microphone. */
    val showMicRecovery: Boolean get() = micDenied && !micGranted
}

class OnboardingGuideMachine {

    /**
     * Builds the initial guide state for app start. A returning user who already completed the
     * guide gets [OnboardingGuideState.visible] = false; a fresh install starts at the mic step
     * (or camera step if mic was already granted by an earlier system flow).
     */
    fun forFirstLaunch(
        completedBefore: Boolean,
        micGranted: Boolean,
        cameraGranted: Boolean,
    ): OnboardingGuideState = OnboardingGuideState(
        visible = !completedBefore,
        step = if (micGranted) OnboardingStep.CAMERA else OnboardingStep.MICROPHONE,
        micGranted = micGranted,
        cameraGranted = cameraGranted,
        completed = completedBefore,
    )

    /**
     * Applies a permission result / current permission snapshot (called from the Activity result
     * callback and on resume). Grants advance the flow; a denial on the mic step arms the
     * recovery card without leaving the step.
     */
    fun onPermissions(
        state: OnboardingGuideState,
        micGranted: Boolean,
        cameraGranted: Boolean,
    ): OnboardingGuideState {
        var next = state.copy(micGranted = micGranted, cameraGranted = cameraGranted)
        if (!micGranted && state.visible && state.step == OnboardingStep.MICROPHONE) {
            next = next.copy(micDenied = true)
        }
        if (micGranted && state.visible && state.step == OnboardingStep.MICROPHONE) {
            next = next.copy(step = OnboardingStep.CAMERA)
        }
        if (cameraGranted && state.visible && state.step == OnboardingStep.CAMERA) {
            next = next.copy(step = OnboardingStep.READY)
        }
        return next
    }

    /** Camera step is optional: skipping lands on the ready step and records the choice. */
    fun skipCamera(state: OnboardingGuideState): OnboardingGuideState =
        state.copy(step = OnboardingStep.READY, cameraSkipped = true)

    /** Explicit Next button; the mic step cannot advance without microphone permission. */
    fun next(state: OnboardingGuideState): OnboardingGuideState = when (state.step) {
        OnboardingStep.MICROPHONE ->
            if (state.micGranted) state.copy(step = OnboardingStep.CAMERA) else state
        OnboardingStep.CAMERA -> state.copy(step = OnboardingStep.READY)
        OnboardingStep.READY -> state
    }

    /** Marks the guide finished and hides the overlay (persisted by the controller). */
    fun finish(state: OnboardingGuideState): OnboardingGuideState =
        state.copy(visible = false, completed = true)
}
