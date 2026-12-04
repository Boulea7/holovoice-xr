package dev.holovoice.xr

import dev.holovoice.xr.audio.MicCapsuleTone
import dev.holovoice.xr.audio.MicCoexistenceEvent
import dev.holovoice.xr.audio.MicCoexistenceMachine
import dev.holovoice.xr.audio.MicFocusState
import dev.holovoice.xr.audio.MicOccupancy
import dev.holovoice.xr.audio.micCapsuleTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14 — microphone occupancy / AudioFocus preemption / recovery state machine and the capsule
 * tone mapping. The Android AudioFocusGate and AudioRecord paths are thin platform wrappers;
 * the transition logic that the acceptance calls out is fully pure and tested here.
 */
class MicCoexistenceStateTest {

    private fun machine() = MicCoexistenceMachine()

    @Test
    fun startsInactiveWithNoFocus() {
        val m = machine()
        assertEquals(MicOccupancy.INACTIVE, m.status.occupancy)
        assertEquals(MicFocusState.NOT_REQUESTED, m.status.focus)
        assertEquals(MicCapsuleTone.IDLE, micCapsuleTone(m.status))
        assertFalse(m.status.warning)
    }

    @Test
    fun captionCapturePublishesLiveOccupancyAndHeldFocus() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(enrollmentOnly = false, sourceModeWire = "unprocessed"))
        assertEquals(MicOccupancy.CAPTIONS, m.status.occupancy)
        assertEquals(MicOccupancy.CAPTIONS, m.status.captureKind)
        assertEquals(MicFocusState.HELD, m.status.focus)
        assertEquals("unprocessed", m.status.sourceModeWire)
        assertTrue(m.status.isCapturing)
        assertEquals(MicCapsuleTone.LIVE, micCapsuleTone(m.status))
        assertFalse(m.status.warning)
    }

    @Test
    fun enrollmentCapturePublishesEnrollingTone() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(enrollmentOnly = true, sourceModeWire = "camcorder"))
        assertEquals(MicOccupancy.ENROLLMENT, m.status.occupancy)
        assertEquals(MicCapsuleTone.ENROLLING, micCapsuleTone(m.status))
    }

    @Test
    fun transientFocusLossPreemptsAndRegainRestoresCaptionCapture() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(false, "unprocessed"))

        m.reduce(MicCoexistenceEvent.FocusLossTransient)
        assertEquals(MicOccupancy.PREEMPTED, m.status.occupancy)
        assertEquals(MicFocusState.LOSS_TRANSIENT, m.status.focus)
        assertTrue(m.status.warning)
        assertEquals(MicCapsuleTone.WARNING, micCapsuleTone(m.status))
        // The kind to restore is remembered.
        assertEquals(MicOccupancy.CAPTIONS, m.status.captureKind)

        m.reduce(MicCoexistenceEvent.FocusRegained)
        assertEquals(MicOccupancy.CAPTIONS, m.status.occupancy)
        assertEquals(MicFocusState.HELD, m.status.focus)
        assertEquals(MicCapsuleTone.LIVE, micCapsuleTone(m.status))
    }

    @Test
    fun permanentFocusLossPreemptsAndRegainRestoresEnrollment() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(true, "mic"))
        m.reduce(MicCoexistenceEvent.FocusLoss)
        assertEquals(MicOccupancy.PREEMPTED, m.status.occupancy)
        assertEquals(MicFocusState.LOSS, m.status.focus)

        m.reduce(MicCoexistenceEvent.FocusRegained)
        assertEquals(MicOccupancy.ENROLLMENT, m.status.occupancy)
    }

    @Test
    fun otherRecorderActivationPreemptsAndClearingRestores() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(false, "unprocessed"))

        m.reduce(MicCoexistenceEvent.OtherRecorderChanged(active = true))
        assertTrue(m.status.otherRecorderActive)
        assertEquals(MicOccupancy.PREEMPTED, m.status.occupancy)

        // Focus regain while another recorder is still active must not falsely restore.
        m.reduce(MicCoexistenceEvent.FocusRegained)
        assertEquals(MicOccupancy.PREEMPTED, m.status.occupancy)

        m.reduce(MicCoexistenceEvent.OtherRecorderChanged(active = false))
        assertFalse(m.status.otherRecorderActive)
        assertEquals(MicOccupancy.CAPTIONS, m.status.occupancy)
        assertEquals(MicFocusState.HELD, m.status.focus)
    }

    @Test
    fun explicitPreemptionRecoveredRestoresCapture() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(false, "unprocessed"))
        m.reduce(MicCoexistenceEvent.FocusLossTransient)
        m.reduce(MicCoexistenceEvent.PreemptionRecovered)
        assertEquals(MicOccupancy.CAPTIONS, m.status.occupancy)
        assertEquals(MicFocusState.HELD, m.status.focus)
    }

    @Test
    fun captureStoppedResetsOccupancyAndFocusButKeepsSourceHint() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.CaptureStarted(false, "camcorder", inputDeviceName = "Space Pro Mic"))
        m.reduce(MicCoexistenceEvent.CaptureStopped)
        assertEquals(MicOccupancy.INACTIVE, m.status.occupancy)
        assertEquals(MicFocusState.NOT_REQUESTED, m.status.focus)
        assertFalse(m.status.isCapturing)
        assertEquals(MicCapsuleTone.IDLE, micCapsuleTone(m.status))
        // Last source/device remain available for the details panel until the next start.
        assertEquals("camcorder", m.status.sourceModeWire)
        assertEquals("Space Pro Mic", m.status.inputDeviceName)
    }

    @Test
    fun focusEventsWhileInactiveDoNotInventAnOccupancy() {
        val m = machine()
        m.reduce(MicCoexistenceEvent.FocusLoss)
        assertEquals(MicOccupancy.INACTIVE, m.status.occupancy)
        assertEquals(MicFocusState.LOSS, m.status.focus)
        m.reduce(MicCoexistenceEvent.FocusRegained)
        assertEquals(MicOccupancy.INACTIVE, m.status.occupancy)
        assertEquals(MicFocusState.HELD, m.status.focus)
    }
}
