package dev.holovoice.xr

import dev.holovoice.xr.diarize.VoiceprintStore
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import dev.holovoice.xr.state.CaptionStateMachine
import dev.holovoice.xr.state.TranscriptHistoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * T15 — caption text correction, speaker color customization and manual merge of split speaker
 * tracks, plus persistence of renamed/colored speakers and edited history.
 */
class SpeakerManagementTest {

    @get:Rule val temp = TemporaryFolder()

    private val machine = CaptionStateMachine()

    private fun caption(
        id: String,
        speakerId: String = "sp-a",
        speakerName: String = "阿明",
        text: String = "原始台词 $id",
    ) = CaptionSegment(
        id = id,
        utteranceId = id,
        speakerId = speakerId,
        speakerName = speakerName,
        isSelf = false,
        text = text,
        translation = "original $id",
        lang = "zh",
        targetLang = "en",
        isFinal = true,
        startMs = 1_000L,
        endMs = 2_000L,
    )

    private fun speaker(id: String, name: String, color: String = "#A78BFA", vector: List<Float> = emptyList()) =
        SpeakerProfile(
            id = id,
            name = name,
            role = SpeakerRole.INTERLOCUTOR,
            colorHex = color,
            enrolled = vector.isNotEmpty(),
            voiceprintVector = vector,
        )

    @Test
    fun editSegmentTextCorrectsAndFlagsTheSegment() {
        val state = machine.initialState().copy(segments = listOf(caption("u1"), caption("u2")))

        val edited = machine.editSegmentText(state, "u1", "  修正后的台词  ")
        val row = edited.segments.first { it.id == "u1" }
        assertEquals("修正后的台词", row.text)
        assertTrue(row.edited)
        // Other rows untouched.
        assertEquals("原始台词 u2", edited.segments.first { it.id == "u2" }.text)

        // Blank edits and unknown ids are no-ops.
        assertEquals(state, machine.editSegmentText(state, "u1", "   "))
        assertEquals(state, machine.editSegmentText(state, "missing", "x"))
    }

    @Test
    fun editedTextFlowsIntoExportRoundTrip() {
        val state = machine.initialState().copy(segments = listOf(caption("u1", text = "海边的风吹过邮局。")))
        val edited = machine.editSegmentText(state, "u1", "海边的风拂过邮局。")
        val markdown = TranscriptFormatter.format(edited.segments, dev.holovoice.xr.model.ExportFormat.MARKDOWN)
        assertTrue(markdown.contains("海边的风拂过邮局。"))
        assertFalse(markdown.contains("海边的风吹过邮局。"))

        val screenplay = TranscriptFormatter.toScreenplay(edited.segments)
        assertTrue(screenplay.contains("海边的风拂过邮局。"))
    }

    @Test
    fun setSpeakerColorAcceptsValidHexAndRejectsGarbage() {
        val state = machine.initialState().copy(speakers = listOf(speaker("sp-a", "阿明")))
        val recolored = machine.setSpeakerColor(state, "sp-a", " #e69f00 ")
        assertEquals("#E69F00", recolored.speakers.single().colorHex)

        val rejected = machine.setSpeakerColor(state, "sp-a", "blue")
        assertEquals("#A78BFA", rejected.speakers.single().colorHex)
        assertEquals(state, machine.setSpeakerColor(state, "sp-a", "#12"))
    }

    @Test
    fun mergeReattributesSegmentsPartialsBookmarksAndCombinesProfiles() {
        val state = machine.initialState().copy(
            speakers = listOf(
                SpeakerClusteringEngineDefaultSelf(),
                speaker("sp-a", "阿明", "#A78BFA", listOf(0.1f, 0.2f)),
                speaker("sp-b", "阿明(另一轨道)", "#34D399"),
            ),
            segments = listOf(
                caption("u1", speakerId = "sp-a", speakerName = "阿明"),
                caption("u2", speakerId = "sp-b", speakerName = "阿明(另一轨道)"),
            ),
            activePartialBySpeaker = mapOf(
                "sp-a" to caption("p1", speakerId = "sp-a", speakerName = "阿明").copy(id = "p1-p", isFinal = false),
                "sp-b" to caption("p2", speakerId = "sp-b", speakerName = "阿明(另一轨道)").copy(id = "p2-p", isFinal = false),
            ),
            bookmarks = listOf(
                dev.holovoice.xr.state.Bookmark(
                    segmentId = "u2", speakerId = "sp-b", speakerName = "阿明(另一轨道)", text = "x",
                ),
            ),
        )

        val merged = machine.mergeSpeakers(state, sourceId = "sp-b", targetId = "sp-a")

        // Source profile removed; target keeps the embedding and gains enrollment.
        assertEquals(listOf("me", "sp-a"), merged.speakers.map { it.id })
        val target = merged.speakers.first { it.id == "sp-a" }
        assertTrue(target.enrolled)
        assertEquals(listOf(0.1f, 0.2f), target.voiceprintVector)
        assertEquals("阿明", target.name)

        // All segments re-attributed to target with the target display name.
        assertTrue(merged.segments.all { it.speakerId == "sp-a" && it.speakerName == "阿明" })
        assertEquals(2, merged.segments.size)

        // Partial map collapses to the target key.
        assertEquals(setOf("sp-a"), merged.activePartialBySpeaker.keys)

        // Bookmark attribution follows the merge.
        assertEquals("sp-a", merged.bookmarks.single().speakerId)
        assertEquals("阿明", merged.bookmarks.single().speakerName)

        // Filter/rename transient state pointing at the source is redirected/cleared.
        val filtered = machine.mergeSpeakers(state.copy(selectedSpeakerFilterId = "sp-b"), "sp-b", "sp-a")
        assertEquals("sp-a", filtered.selectedSpeakerFilterId)
    }

    @Test
    fun mergeGuardsSameIdAndUnknownSpeakers() {
        val state = machine.initialState().copy(speakers = listOf(speaker("sp-a", "a"), speaker("sp-b", "b")))
        assertEquals(state, machine.mergeSpeakers(state, "sp-a", "sp-a"))
        assertEquals(state, machine.mergeSpeakers(state, "nope", "sp-a"))
        assertEquals(state, machine.mergeSpeakers(state, "sp-a", "nope"))
    }

    @Test
    fun renamedAndRecoloredSpeakerWithoutEmbeddingPersistsAcrossStoreReload() {
        val file = File(temp.root, "voiceprints.json")
        val store = VoiceprintStore(file)
        val roster = listOf(
            SpeakerProfile(id = "me", name = "Me", role = SpeakerRole.SELF, colorHex = "#38BDF8", enrolled = true),
            speaker("sp-1", "杨闯", color = "#E69F00"),
        )
        assertTrue(store.saveSpeakers(roster))

        val reloaded = VoiceprintStore(file).loadSpeakers()
        val yang = reloaded.firstOrNull { it.id == "sp-1" }
        assertTrue("renamed interlocutor must survive reload", yang != null)
        assertEquals("杨闯", yang!!.name)
        assertEquals("#E69F00", yang.colorHex)
    }

    @Test
    fun editedFlagSurvivesHistoryRoundTrip() {
        val file = File(temp.root, "history-edit.json")
        val store = TranscriptHistoryStore(file)
        val edited = caption("u1").copy(edited = true, text = "更正后")
        assertTrue(store.save(listOf(edited)))
        val reloaded = store.load().single()
        assertTrue(reloaded.edited)
        assertEquals("更正后", reloaded.text)
    }

    private fun SpeakerClusteringEngineDefaultSelf(): SpeakerProfile =
        dev.holovoice.xr.diarize.SpeakerClusteringEngine.defaultSelfSpeaker()
}
