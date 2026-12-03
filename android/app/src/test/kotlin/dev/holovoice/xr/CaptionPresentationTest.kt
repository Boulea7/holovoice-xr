package dev.holovoice.xr

import androidx.compose.ui.graphics.luminance
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.state.CaptionStateMachine
import dev.holovoice.xr.ui.HoloVoiceTokens
import dev.holovoice.xr.ui.captionFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CaptionPresentationTest {
    @Test
    fun reportsCaptureFailuresAndExportResultsBeforeFirstCaption() {
        val initial = CaptionStateMachine().initialState()
        for (mode in DisplayMode.entries) {
            val idle = initial.copy(displayMode = mode, connectionStatus = ConnectionStatus.IDLE)
            assertNull(idle.headlineCaption)
            assertNull(captionFeedback(idle) { it.toString() })
            val failed = idle.copy(connectionStatus = ConnectionStatus.ERROR, statusBanner = "Microphone muted")
            assertEquals("Microphone muted", captionFeedback(failed) { it.toString() })
            assertEquals(R.string.caption_retry_hint.toString(), captionFeedback(failed.copy(statusBanner = null)) { it.toString() })
            assertEquals("Export saved", captionFeedback(idle.copy(statusBanner = "Export saved")) { it.toString() })
        }
    }

    @Test
    fun speakerColorsStayReadableWithoutJumpingAtTheBrightnessThreshold() {
        val darker = HoloVoiceTokens.parseSpeakerColor("#6F6F6F")
        val lighter = HoloVoiceTokens.parseSpeakerColor("#707070")
        assertTrue(abs(darker.red - lighter.red) <= 2f / 255f)
        val blue = HoloVoiceTokens.parseSpeakerColor("#38BDF8")
        assertTrue(blue.red < blue.green && blue.green < blue.blue)
        assertTrue(blue.luminance() <= 0.163f)
    }
}
