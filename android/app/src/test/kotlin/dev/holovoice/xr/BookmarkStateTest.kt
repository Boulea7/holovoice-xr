package dev.holovoice.xr

import dev.holovoice.xr.state.Bookmark
import dev.holovoice.xr.state.BookmarkStore
import dev.holovoice.xr.state.CaptionStateMachine
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.ui.CaptionTelemetry
import dev.holovoice.xr.ui.CaptionTelemetryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * T16 — bookmark add/remove in controller state, persisted record round-trip, telemetry
 * relocation model and bookmark markers in exports.
 */
class BookmarkStateTest {

    @get:Rule val temp = TemporaryFolder()

    private val machine = CaptionStateMachine()

    private fun segment(id: String, text: String = "真实台词 $id", utteranceId: String = id) =
        CaptionSegment(
            id = id,
            utteranceId = utteranceId,
            speakerId = "speaker-1",
            speakerName = "林",
            isSelf = false,
            text = text,
            translation = "real line $id",
            lang = "zh",
            targetLang = "en",
            isFinal = true,
            confidence = 0.91f,
            startMs = 1_000L,
            endMs = 2_000L,
        )

    @Test
    fun pinAddsRecordAndSecondToggleRemovesIt() {
        var state = machine.initialState()
        assertFalse(state.bookmarkedSegmentIds.contains("u1"))

        state = machine.toggleBookmark(state, segment("u1"), nowMs = 123L)
        assertEquals(setOf("u1"), state.bookmarkedSegmentIds)
        val record = state.bookmarks.single()
        assertEquals("u1", record.segmentId)
        assertEquals("林", record.speakerName)
        assertEquals("真实台词 u1", record.text)
        assertEquals("real line u1", record.translation)
        assertEquals(123L, record.createdAtMs)

        state = machine.toggleBookmark(state, segment("u1"), nowMs = 456L)
        assertTrue(state.bookmarks.isEmpty())
        assertFalse(state.bookmarkedSegmentIds.contains("u1"))
    }

    @Test
    fun pinsAccumulateAndCapAtStoreLimit() {
        var state = machine.initialState()
        repeat(BookmarkStore.MAX_BOOKMARKS + 5) { i ->
            state = machine.toggleBookmark(state, segment("u$i"), nowMs = i.toLong())
        }
        assertEquals(BookmarkStore.MAX_BOOKMARKS, state.bookmarks.size)
        // The oldest pins are trimmed, newest survive.
        assertTrue(state.bookmarkedSegmentIds.contains("u204"))
        assertFalse(state.bookmarkedSegmentIds.contains("u0"))
    }

    @Test
    fun restoreBookmarksDeduplicatesBySegmentId() {
        val restored = listOf(
            Bookmark("a", speakerName = "A", text = "one"),
            Bookmark("a", speakerName = "A", text = "one duplicate"),
            Bookmark("b", speakerName = "B", text = "two"),
        )
        val state = machine.restoreBookmarks(machine.initialState(), restored)
        assertEquals(listOf("a", "b"), state.bookmarks.map { it.segmentId })
    }

    @Test
    fun bookmarkStoreRoundTripsRecordsThroughJsonFile() {
        val file = File(temp.root, "bookmarks.json")
        val store = BookmarkStore(file)
        assertTrue(store.load().isEmpty())

        val records = listOf(
            Bookmark("u1", "u1", "speaker-1", "林", "第一句", "first", 1000L, 10L),
            Bookmark("u2", "u2", "speaker-2", "Alex", "Second", null, 2000L, 20L),
        )
        assertTrue(store.save(records))
        assertTrue(file.isFile)

        val reloaded = BookmarkStore(file).load()
        assertEquals(records, reloaded)
    }

    @Test
    fun corruptedBookmarkFileFallsBackToEmpty() {
        val file = File(temp.root, "bookmarks.json")
        file.writeText("{not valid json")
        assertEquals(emptyList<Bookmark>(), BookmarkStore(file).load())
    }

    @Test
    fun markdownExportMarksOnlyBookmarkedSegments() {
        val segments = listOf(segment("u1"), segment("u2"))
        val plain = TranscriptFormatter.format(segments, ExportFormat.MARKDOWN)
        assertFalse(plain.contains("★"))

        val marked = TranscriptFormatter.format(
            segments,
            ExportFormat.MARKDOWN,
            bookmarkedIds = setOf("u2"),
        )
        val lines = marked.lines()
        val u1Line = lines.first { it.contains("真实台词 u1") }
        val u2Line = lines.first { it.contains("真实台词 u2") }
        assertFalse(u1Line.contains("★"))
        assertTrue(u2Line.contains("★"))
    }

    @Test
    fun telemetryLinesRelocateOperationalFieldsIntoMetadata() {
        val seg = segment("u1").copy(
            isFinal = false,
            confidence = 0.87f,
            emotion = "happy",
        )
        val speaker = SpeakerProfile(
            id = "speaker-1",
            name = "林",
            colorHex = "#A78BFA",
            anchor = SpatialAnchor3D(azimuthDeg = -32f, anchorSource = "face_track"),
        )
        val lines = CaptionTelemetry.lines(
            segment = seg,
            speaker = speaker,
            tier = ComputeTier.ON_DEVICE_OFFLINE,
            streamingLabel = "Streaming",
            lockedLabel = "Locked",
        ).associateBy { it.kind }

        assertEquals("on_device", lines[CaptionTelemetryKind.TIER]?.value)
        assertEquals("Streaming", lines[CaptionTelemetryKind.STATE]?.value)
        assertEquals("87%", lines[CaptionTelemetryKind.CONFIDENCE]?.value)
        assertEquals("ZH → EN", lines[CaptionTelemetryKind.LANGUAGE_PAIR]?.value)
        assertEquals("-32°", lines[CaptionTelemetryKind.AZIMUTH]?.value)
        assertEquals("face_track", lines[CaptionTelemetryKind.ANCHOR_SOURCE]?.value)
        assertEquals("happy", lines[CaptionTelemetryKind.EMOTION]?.value)
    }

    @Test
    fun neutralAndUnknownEmotionsAreNotShownAsTelemetry() {
        val seg = segment("u1").copy(emotion = "neutral")
        val lines = CaptionTelemetry.lines(seg, null, ComputeTier.MAC_LAN)
        assertFalse(lines.any { it.kind == CaptionTelemetryKind.EMOTION })
        // No speaker anchor -> no azimuth rows.
        assertFalse(lines.any { it.kind == CaptionTelemetryKind.AZIMUTH })
    }
}
