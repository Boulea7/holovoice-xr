package dev.holovoice.xr

import dev.holovoice.xr.state.OnboardingGuideMachine
import dev.holovoice.xr.state.OnboardingStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T09 — first-launch three-step guide rules: step progression, camera skip, microphone denial
 * recovery state, and completion/dismiss persistence intent.
 */
class OnboardingGuideStateTest {

    private val machine = OnboardingGuideMachine()

    @Test
    fun freshInstallStartsAtMicrophoneStepAndVisible() {
        val state = machine.forFirstLaunch(completedBefore = false, micGranted = false, cameraGranted = false)
        assertTrue(state.visible)
        assertEquals(OnboardingStep.MICROPHONE, state.step)
        assertEquals(1, state.stepNumber)
        assertFalse(state.showMicRecovery)
        assertFalse(state.completed)
    }

    @Test
    fun returningUserWhoCompletedGuideDoesNotSeeItAgain() {
        val state = machine.forFirstLaunch(completedBefore = true, micGranted = true, cameraGranted = false)
        assertFalse(state.visible)
        assertTrue(state.completed)
    }

    @Test
    fun alreadyGrantedMicSkipsToCameraStep() {
        val state = machine.forFirstLaunch(completedBefore = false, micGranted = true, cameraGranted = false)
        assertEquals(OnboardingStep.CAMERA, state.step)
        assertEquals(2, state.stepNumber)
    }

    @Test
    fun micGrantResultAdvancesToCameraAndDenialArmsRecoveryCard() {
        var state = machine.forFirstLaunch(completedBefore = false, micGranted = false, cameraGranted = false)

        // User denies the microphone request: stay on step 1 and show the recovery card.
        state = machine.onPermissions(state, micGranted = false, cameraGranted = false)
        assertEquals(OnboardingStep.MICROPHONE, state.step)
        assertTrue(state.micDenied)
        assertTrue(state.showMicRecovery)

        // Retry / system settings flow eventually grants: advance to the camera step.
        state = machine.onPermissions(state, micGranted = true, cameraGranted = false)
        assertEquals(OnboardingStep.CAMERA, state.step)
        assertFalse(state.showMicRecovery)
        assertTrue(state.micGranted)
    }

    @Test
    fun nextButtonCannotLeaveMicrophoneStepWithoutPermission() {
        val state = machine.forFirstLaunch(completedBefore = false, micGranted = false, cameraGranted = false)
        // Explicit Next on the mic step is a no-op until permission is granted.
        assertEquals(OnboardingStep.MICROPHONE, machine.next(state).step)

        // The permission result itself advances to the camera step; Next then moves to ready.
        val granted = machine.onPermissions(state, micGranted = true, cameraGranted = false)
        assertEquals(OnboardingStep.CAMERA, granted.step)
        assertEquals(OnboardingStep.READY, machine.next(granted).step)
    }

    @Test
    fun cameraStepCanBeSkippedToReadyAndCameraGrantAutoAdvances() {
        val cameraStep = machine.forFirstLaunch(completedBefore = false, micGranted = true, cameraGranted = false)
        assertEquals(OnboardingStep.CAMERA, cameraStep.step)

        val skipped = machine.skipCamera(cameraStep)
        assertEquals(OnboardingStep.READY, skipped.step)
        assertTrue(skipped.cameraSkipped)
        assertEquals(3, skipped.stepNumber)
        assertTrue(skipped.isLastStep)

        // Granting camera on the camera step also moves to ready without an explicit skip.
        val grantedCamera = machine.onPermissions(cameraStep, micGranted = true, cameraGranted = true)
        assertEquals(OnboardingStep.READY, grantedCamera.step)
        assertTrue(grantedCamera.cameraGranted)
    }

    @Test
    fun finishHidesGuideAndMarksCompleted() {
        val ready = machine.skipCamera(
            machine.forFirstLaunch(completedBefore = false, micGranted = true, cameraGranted = false),
        )
        val finished = machine.finish(ready)
        assertFalse(finished.visible)
        assertTrue(finished.completed)
        // The controller persists this flag via OnboardingGuideStore; the machine state is the
        // single source the overlay visibility binds to.
    }

    @Test
    fun permissionSnapshotAfterGuideClosedDoesNotReopenItButKeepsPermissionFlags() {
        var state = machine.finish(
            machine.forFirstLaunch(completedBefore = false, micGranted = false, cameraGranted = false),
        )
        assertFalse(state.visible)
        // A later permission callback updates the granted flags even while the overlay is closed;
        // the welcome surface renders its own recovery card from HoloVoiceUiState.micPermissionGranted.
        state = machine.onPermissions(state, micGranted = false, cameraGranted = false)
        assertFalse(state.visible)
        assertFalse(state.micGranted)
        assertFalse(state.cameraGranted)
    }
}
