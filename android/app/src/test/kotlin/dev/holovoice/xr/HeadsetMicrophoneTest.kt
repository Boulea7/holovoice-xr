package dev.holovoice.xr

import dev.holovoice.xr.audio.HeadsetMicrophone
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadsetMicrophoneTest {
    @Test
    fun phoneInputLeavesHeadsetAvailableForTemporaryEnrollment() {
        val microphone = HeadsetMicrophone()
        val enrollment = requireNotNull(microphone.acquire(enrollmentOnly = true))
        assertTrue(enrollment.enrollmentOnly)
        assertSame(enrollment, microphone.active)
        assertTrue(microphone.release(enrollmentOnly = true))
        assertNull(microphone.active)
    }

    @Test
    fun enrollmentSharesHeadsetCaptureWhileItIsStillStartingAndDoesNotStopIt() {
        val microphone = HeadsetMicrophone()
        val session = requireNotNull(microphone.acquire(enrollmentOnly = false))
        assertNull(microphone.acquire(enrollmentOnly = true))
        assertFalse(microphone.release(enrollmentOnly = true))
        assertSame(session, microphone.active)
    }

    @Test
    fun aLateEnrollmentCallbackCannotStopReplacementCaptionCapture() {
        val microphone = HeadsetMicrophone()
        val enrollment = requireNotNull(microphone.acquire(enrollmentOnly = true))
        val session = requireNotNull(microphone.acquire(enrollmentOnly = false))
        assertNotSame(enrollment, microphone.active)
        assertFalse(microphone.release(enrollmentOnly = true))
        assertSame(session, microphone.active)
        assertTrue(microphone.release(enrollmentOnly = false))
        assertNull(microphone.active)
    }
}
