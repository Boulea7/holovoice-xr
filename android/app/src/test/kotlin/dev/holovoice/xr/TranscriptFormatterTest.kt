package dev.holovoice.xr

import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptFormatterTest {

    private val sampleSegments = listOf(
        CaptionSegment(
            id = "2",
            utteranceId = "u2",
            speakerId = "me",
            speakerName = "Me",
            isSelf = true,
            text = "Let's test the bilingual export.",
            translation = "我们来测试双语导出。",
            isFinal = true,
            startMs = 65_250L,
            endMs = 68_500L,
        ),
        CaptionSegment(
            id = "1",
            utteranceId = "u1",
            speakerId = "speaker-1",
            speakerName = "Speaker 1",
            isSelf = false,
            text = "Spatial captions are locked.",
            translation = "空间字幕已锁定。",
            isFinal = true,
            startMs = 1_500L,
            endMs = 4_125L,
        ),
    )

    @Test
    fun formatsSrtChronologicallyWithCommaMillisAndBilingualLines() {
        val srt = TranscriptFormatter.format(sampleSegments, ExportFormat.SRT, includeTranslation = true)
        assertTrue(srt.startsWith("1\n00:00:01,500 --> 00:00:04,125\n[Speaker 1] Spatial captions are locked.\n空间字幕已锁定。"))
        assertTrue(srt.contains("2\n00:01:05,250 --> 00:01:08,500\n[Me] Let's test the bilingual export.\n我们来测试双语导出。"))
    }

    @Test
    fun formatsWebVttWithHeaderDotMillisAndVoiceTags() {
        val vtt = TranscriptFormatter.format(sampleSegments, ExportFormat.VTT, includeTranslation = false)
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("00:00:01.500 --> 00:00:04.125\n<v Speaker 1>Spatial captions are locked."))
        assertTrue(!vtt.contains("空间字幕已锁定"))
    }

    @Test
    fun formatsMarkdownGroupedBySpeakerWithParticipantsMetadata() {
        val md = TranscriptFormatter.format(sampleSegments, ExportFormat.MARKDOWN, includeTranslation = true)
        assertTrue(md.contains("# HoloVoice XR Session"))
        assertTrue(md.contains("- **Participants:** Speaker 1, Me"))
        assertTrue(md.contains("### Speaker 1 · `00:01`"))
        assertTrue(md.contains("### Me _(Self)_ · `01:05`"))
        assertTrue(md.contains("  > 我们来测试双语导出。"))
    }

    @Test
    fun timestampFormattingEdgeCases() {
        assertEquals("00:00:00,000", TranscriptFormatter.formatTimestamp(-50L, ','))
        assertEquals("01:02:03.004", TranscriptFormatter.formatTimestamp(3_723_004L, '.'))
    }
}
