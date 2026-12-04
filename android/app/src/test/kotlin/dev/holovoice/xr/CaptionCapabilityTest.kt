package dev.holovoice.xr

import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.state.TranscriptHistoryNamespace
import dev.holovoice.xr.state.TranscriptHistoryStore
import dev.holovoice.xr.ui.CaptionEventLabels
import dev.holovoice.xr.ui.parseHotwordDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * T17 — caption capability batch: durable history round-trip (including event tags), the
 * restart-safe hist: namespace, hotword draft parsing/bounds, localized event-label coverage and
 * the screenplay/台词本 formatter with event tags and bookmark stars.
 */
class CaptionCapabilityTest {

    @get:Rule val temp = TemporaryFolder()

    private fun segment(
        id: String,
        speaker: String = "林",
        text: String = "真实台词 $id",
        events: List<String> = emptyList(),
        emotion: String? = null,
    ) = CaptionSegment(
        id = id,
        utteranceId = id,
        speakerId = "speaker-1",
        speakerName = speaker,
        isSelf = false,
        text = text,
        translation = "translation $id",
        lang = "zh",
        targetLang = "en",
        isFinal = true,
        confidence = 0.9f,
        emotion = emotion,
        events = events,
        startMs = 1_000L + id.hashCode().mod(1000),
        endMs = 2_000L,
    )

    @Test
    fun historyStoreRoundTripsSegmentsIncludingEvents() {
        val file = File(temp.root, "history.json")
        val store = TranscriptHistoryStore(file)
        assertTrue(store.load().isEmpty())

        val segments = listOf(
            segment("u1", events = listOf("laughter", "applause"), emotion = "happy"),
            segment("u2", speaker = "Alex", text = "Second line", events = listOf("music")),
        )
        assertTrue(store.save(segments))

        val reloaded = TranscriptHistoryStore(file).load()
        assertEquals(2, reloaded.size)
        assertEquals(listOf("laughter", "applause"), reloaded.first { it.id == "u1" }.events)
        assertEquals("happy", reloaded.first { it.id == "u1" }.emotion)
        assertEquals("Alex", reloaded.first { it.id == "u2" }.speakerName)
        assertEquals(ExportFormat.SCREENPLAY.extension, "txt")
    }

    @Test
    fun corruptedHistoryFileFallsBackToEmpty() {
        val file = File(temp.root, "history.json")
        file.writeText("<<not json>>")
        assertEquals(emptyList<CaptionSegment>(), TranscriptHistoryStore(file).load())
    }

    @Test
    fun historyNamespaceIsIdempotentAndSeparatesRestoredIdsFromNewEngineIds() {
        val restored = TranscriptHistoryNamespace.restore(listOf(segment("ondev-1")))
        val namespaced = restored.single()
        assertEquals("hist:ondev-1", namespaced.id)
        assertEquals("hist:ondev-1", namespaced.utteranceId)

        // Applying again (re-persisted history reloaded) must not double-prefix.
        val twice = TranscriptHistoryNamespace.restore(restored).single()
        assertEquals("hist:ondev-1", twice.id)

        // A fresh engine utterance id stays unprefixed and therefore cannot upsert the restored row.
        val fresh = segment("ondev-1")
        assertFalse(fresh.utteranceId == namespaced.utteranceId)
    }

    @Test
    fun historyStoreCapsPersistedRows() {
        val file = File(temp.root, "history-cap.json")
        val store = TranscriptHistoryStore(file)
        val many = (0 until TranscriptHistoryStore.MAX_PERSISTED + 20).map { segment("u$it") }
        assertTrue(store.save(many))
        assertEquals(TranscriptHistoryStore.MAX_PERSISTED, store.load().size)
    }

    @Test
    fun hotwordDraftSplitsSeparatorsTrimsDedupesAndBounds() {
        val draft = "HoloVoice, PICO Space Pro\n杨闯；术语A;术语A，  多 词 语 "
        val terms = parseHotwordDraft(draft)
        assertEquals(
            listOf("HoloVoice", "PICO Space Pro", "杨闯", "术语A", "多 词 语"),
            terms,
        )
        val longDraft = (0 until 250).joinToString("\n") { "term$it" }
        assertEquals(200, parseHotwordDraft(longDraft).size)
    }

    @Test
    fun eventAndEmotionIdsAllMapToNonZeroStringResources() {
        CaptionEventLabels.knownEventIds.forEach { id ->
            assertTrue("event label for $id", CaptionEventLabels.eventLabelRes(id) != 0)
        }
        CaptionEventLabels.knownEmotionIds.forEach { id ->
            assertTrue("emotion label for $id", CaptionEventLabels.emotionLabelRes(id) != 0)
        }
        // Unknown ids fall back to the generic sound-event label instead of crashing.
        assertEquals(
            CaptionEventLabels.eventLabelRes("future_event_xyz"),
            CaptionEventLabels.eventLabelRes("audio_event"),
        )
        assertTrue(CaptionEventLabels.isDisplayableEmotion("happy"))
        assertFalse(CaptionEventLabels.isDisplayableEmotion("neutral"))
        assertFalse(CaptionEventLabels.isDisplayableEmotion(null))
    }

    @Test
    fun screenplayFormatRendersSpeakerBlocksTranslationsEventsAndBookmarkStar() {
        val segments = listOf(
            segment("u1", events = listOf("laughter"), emotion = "happy"),
            segment("u2"),
        )
        val text = TranscriptFormatter.toScreenplay(
            segments = segments,
            includeTranslation = true,
            sessionTitle = "测试剧本",
            bookmarkedIds = setOf("u2"),
        )
        assertTrue(text.startsWith("# 测试剧本\n"))
        assertTrue(text.contains("【林】\n真实台词 u1\n"))
        assertTrue(text.contains("    translation u1\n"))
        assertTrue(text.contains("    [laughter]\n"))
        assertTrue(text.contains("【林】 ★\n"))
        // Bookmark star is on u2's block, not u1's.
        val u1Block = text.substringAfter("【林】\n真实台词 u1").substringBefore("【林】")
        assertFalse(u1Block.contains("★"))
    }

    @Test
    fun screenplayEmptyStateIsExplicit() {
        val text = TranscriptFormatter.toScreenplay(emptyList())
        assertTrue(text.contains("_No captions recorded yet._"))
    }

    @Test
    fun screenplayIsReachableThroughTheFormatDispatcher() {
        val text = TranscriptFormatter.format(listOf(segment("u1")), ExportFormat.SCREENPLAY)
        assertTrue(text.contains("【林】"))
    }
}
