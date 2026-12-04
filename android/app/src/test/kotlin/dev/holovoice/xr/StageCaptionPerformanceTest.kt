package dev.holovoice.xr

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.state.HoloVoiceUiState
import dev.holovoice.xr.ui.CaptionTypewriter
import dev.holovoice.xr.ui.StageCardPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T01 — galgame performance merged into person-anchored cards:
 * deterministic typewriter timing (streaming char-by-char + final typewriter retained),
 * and per-speaker stage card selection with on-card history and bilingual lines preserved.
 */
class StageCaptionPerformanceTest {

    private fun caption(
        id: String,
        utteranceId: String,
        speakerId: String = "speaker-1",
        text: String,
        translation: String? = null,
        isFinal: Boolean = false,
        startMs: Long = 0L,
        endMs: Long = 100L,
    ) = CaptionSegment(
        id = id,
        utteranceId = utteranceId,
        speakerId = speakerId,
        speakerName = "Speaker 1",
        isSelf = false,
        text = text,
        translation = translation,
        lang = "zh",
        targetLang = "en",
        isFinal = isFinal,
        startMs = startMs,
        endMs = endMs,
    )

    @Test
    fun typewriterShowsFirstCharImmediatelyAndAdvancesInFixedSteps() {
        val tw = CaptionTypewriter(charsPerTick = 2)
        tw.bind("u1", "你好世界")
        assertEquals(1, tw.revealedChars)
        assertEquals("你", tw.displayedText())
        assertFalse(tw.isFinished)

        assertEquals(3, tw.tick())
        assertEquals("你好世", tw.displayedText())
        assertEquals(4, tw.tick())
        assertTrue(tw.isFinished)
        assertEquals("你好世界", tw.displayedText())
        // Ticks after completion are no-ops.
        assertEquals(4, tw.tick())
    }

    @Test
    fun streamingPartialGrowthKeepsCursorAndRevealsNewCharsCharacterByCharacter() {
        val tw = CaptionTypewriter(charsPerTick = 1)
        tw.bind("u1", "你好")
        tw.tick() // reveal 2
        assertEquals("你好", tw.displayedText())

        // ASR extends the same utterance with more text; the cursor must not reset.
        tw.bind("u1", "你好，空间")
        assertEquals(2, tw.revealedChars)
        assertEquals("你好", tw.displayedText())
        tw.tick()
        assertEquals(3, tw.revealedChars)
        assertEquals("你好，", tw.displayedText())
        tw.tick()
        tw.tick()
        assertTrue(tw.isFinished)
        assertEquals("你好，空间", tw.displayedText())
    }

    @Test
    fun finalSegmentContinuesTheSameTypewriterInsteadOfJumpingToFullText() {
        val tw = CaptionTypewriter(charsPerTick = 3)
        // Streaming partial already revealed part of the line.
        tw.bind("u9", "我们明天")
        tw.tick() // initial 1 + step 3 -> 4 (whole short partial)
        assertEquals(4, tw.revealedChars)

        // Final arrives with the complete sentence (possibly corrected/extended).
        tw.bind("u9", "我们明天下午三点开会")
        assertEquals("final bind must preserve the reveal cursor", 4, tw.revealedChars)
        assertFalse(tw.isFinished)
        tw.tick()
        assertEquals(7, tw.revealedChars)
        // The UI never shows the full final line before the typewriter catches up.
        assertTrue(tw.displayedText().length < "我们明天下午三点开会".length)
        while (!tw.isFinished) tw.tick()
        assertEquals("我们明天下午三点开会", tw.displayedText())
    }

    @Test
    fun newUtteranceResetsTheRevealAndEmptyTextStaysEmpty() {
        val tw = CaptionTypewriter()
        tw.bind("u1", "第一条台词")
        while (!tw.isFinished) tw.tick()
        assertEquals("第一条台词", tw.displayedText())

        tw.bind("u2", "第二条")
        assertEquals(1, tw.revealedChars)
        assertEquals("第", tw.displayedText())

        tw.bind("u3", "")
        assertEquals(0, tw.revealedChars)
        assertEquals("", tw.displayedText())
        assertTrue(tw.isFinished)
    }

    @Test
    fun stageCardsSelectActiveInterlocutorsOrderedByLastSpeechAndCapAtFour() {
        val speakers = listOf(
            SpeakerProfile(id = "me", name = "Me", role = dev.holovoice.xr.model.SpeakerRole.SELF),
            SpeakerProfile(id = "s1", name = "A", lastSpokeMs = 100L),
            SpeakerProfile(id = "s2", name = "B", lastSpokeMs = 400L),
            SpeakerProfile(id = "s3", name = "C", lastSpokeMs = 300L),
            SpeakerProfile(id = "s4", name = "D", lastSpokeMs = 200L),
            SpeakerProfile(id = "s5", name = "E", lastSpokeMs = 500L),
            // Speaker with no caption yet must not get a card.
            SpeakerProfile(id = "s6", name = "F", lastSpokeMs = 600L),
        )
        val segments = listOf(
            caption("f1", "u1", "s1", "A line", isFinal = true, endMs = 100L),
            caption("f2", "u2", "s2", "B line", isFinal = true, endMs = 400L),
            caption("f3", "u3", "s3", "C line", isFinal = true, endMs = 300L),
            caption("f4", "u4", "s4", "D line", isFinal = true, endMs = 200L),
            caption("f5", "u5", "s5", "E line", isFinal = true, endMs = 500L),
        )
        val state = HoloVoiceUiState(speakers = speakers, segments = segments)

        val cards = StageCardPresentation.selectCards(state)
        assertEquals(StageCardPresentation.MAX_STAGE_CARDS, 4)
        // Most recently spoken first: E(500), B(400), C(300), D(200); A(100) is the fifth -> capped out.
        assertEquals(listOf("s5", "s2", "s3", "s4"), cards.map { it.speakerId })
        assertEquals("E", cards.first().speakerName)

        // Explicit smaller cap is honoured and never exceeds the hard product cap.
        assertEquals(listOf("s5", "s2"), StageCardPresentation.selectCards(state, maxCards = 2).map { it.speakerId })
        assertEquals(4, StageCardPresentation.selectCards(state, maxCards = 99).size)
    }

    @Test
    fun cardCarriesLiveCurrentCaptionAndRecentFinalHistoryWithBilingualLines() {
        val speakers = listOf(
            SpeakerProfile(id = "me", name = "Me", role = dev.holovoice.xr.model.SpeakerRole.SELF),
            SpeakerProfile(id = "s1", name = "张三", colorHex = "#38BDF8", lastSpokeMs = 900L),
        )
        val segments = listOf(
            caption("h1", "u-old-1", "s1", "你好", translation = "Hello", isFinal = true, endMs = 100L),
            caption("h2", "u-old-2", "s1", "我们开始", translation = "Let us begin", isFinal = true, endMs = 400L),
            // Current finalized utterance also in segments must not duplicate into history.
            caption("cur", "u-cur", "s1", "今天讨论空间字幕", translation = "We discuss spatial captions today",
                isFinal = true, endMs = 900L),
        )
        val livePartial = caption("cur-p", "u-cur", "s1", "今天讨论空间字幕",
            translation = "We discuss spatial captions today", isFinal = false, endMs = 905L)
        val state = HoloVoiceUiState(
            speakers = speakers,
            segments = segments,
            activePartialBySpeaker = mapOf("s1" to livePartial),
        )

        val card = StageCardPresentation.selectCards(state).single()
        // Partial takes precedence as the live current line.
        assertEquals("u-cur", card.current?.utteranceId)
        assertEquals("今天讨论空间字幕", card.current?.text)
        assertEquals("We discuss spatial captions today", card.current?.translation)
        // History keeps the two older finalized turns, chronological, with translations.
        assertEquals(listOf("u-old-1", "u-old-2"), card.history.map { it.utteranceId })
        assertEquals("Hello", card.history.first().translation)
        assertEquals("Let us begin", card.history.last().translation)
        assertEquals("#38BDF8", card.colorHex)

        // historyPerCard=0 disables the on-card backlog without dropping the current line.
        val noHistory = StageCardPresentation.selectCards(state, historyPerCard = 0).single()
        assertTrue(noHistory.history.isEmpty())
        assertEquals("u-cur", noHistory.current?.utteranceId)
    }
}
