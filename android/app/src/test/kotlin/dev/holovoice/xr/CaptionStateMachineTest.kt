package dev.holovoice.xr

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.state.CaptionStateMachine
import dev.holovoice.xr.state.HoloVoiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionStateMachineTest {

    private val machine = CaptionStateMachine()

    @Test
    fun partialUpdatesThenLocksFinalWithoutDuplication() {
        var state = machine.initialState()
        val partial = CaptionSegment(
            id = "u1-p",
            utteranceId = "u1",
            speakerId = "alice",
            speakerName = "Alice",
            isSelf = false,
            text = "Hello spatial",
            isFinal = false,
            startMs = 1000L,
            endMs = 1500L,
        )
        state = machine.ingestCaption(state, partial)
        assertEquals("Hello spatial", state.latestCaptionForSpeaker("alice")?.text)
        assertFalse(state.latestCaptionForSpeaker("alice")!!.isFinal)
        assertEquals(0, state.segments.size)

        val locked = partial.copy(
            id = "u1",
            text = "Hello spatial world.",
            translation = "你好，空间世界。",
            isFinal = true,
            endMs = 2400L,
        )
        state = machine.ingestCaption(state, locked)
        assertNull(state.activePartialBySpeaker["alice"])
        assertEquals(1, state.segments.size)
        assertEquals("Hello spatial world.", state.latestCaptionForSpeaker("alice")?.text)
        assertTrue(state.latestCaptionForSpeaker("alice")!!.isFinal)

        // Duplicate final for same utterance updates in-place instead of duplicating
        val revised = locked.copy(text = "Hello spatial world!")
        state = machine.ingestCaption(state, revised)
        assertEquals(1, state.segments.size)
        assertEquals("Hello spatial world!", state.segments.first().text)
    }

    @Test
    fun modeSwitchingPreservesCaptionsAndResetsGalgameBacklog() {
        var state = machine.initialState()
        state = machine.switchMode(state, DisplayMode.GALGAME_VN)
        state = machine.toggleGalgameBacklog(state)
        assertEquals(DisplayMode.GALGAME_VN, state.displayMode)
        assertTrue(state.galgameBacklogOpen)

        val choice = HoloVoiceUiState.defaultQuickReplies().first()
        state = machine.selectQuickReply(state, choice, nowMs = 5000L)
        assertEquals(1, state.segments.size)
        assertTrue(state.segments.first().isSelf)
        assertEquals(listOf(choice.label), state.rememberedQuickReplies)

        // Switching away to Feishu Calm closes Galgame backlog while preserving transcript
        state = machine.switchMode(state, DisplayMode.FEISHU_CALM)
        assertEquals(DisplayMode.FEISHU_CALM, state.displayMode)
        assertFalse(state.galgameBacklogOpen)
        assertEquals(1, state.segments.size)
    }

    @Test
    fun feishuTranscriptSearchFilterRenameAndExport() {
        var state = machine.initialState()
        state = machine.ingestCaption(
            state,
            CaptionSegment(
                id = "s1",
                utteranceId = "s1",
                speakerId = "alice",
                speakerName = "Alice",
                isSelf = false,
                text = "Check the 16KB ELF alignment.",
                translation = "检查 16KB ELF 对齐。",
                isFinal = true,
                startMs = 1000L,
                endMs = 3000L,
            ),
        )
        state = machine.ingestCaption(
            state,
            CaptionSegment(
                id = "s2",
                utteranceId = "s2",
                speakerId = "me",
                speakerName = "Me",
                isSelf = true,
                text = "Confirmed on arm64-v8a.",
                translation = "已在 arm64-v8a 确认。",
                isFinal = true,
                startMs = 3500L,
                endMs = 5200L,
            ),
        )

        // Rename Alice -> Dr. Alice Lin and verify transcript updates
        state = machine.openRenameSpeaker(state, "alice")
        state = machine.updateRenameDraft(state, "Dr. Alice Lin")
        state = machine.commitRenameSpeaker(state)
        assertEquals("Dr. Alice Lin", state.speakers.first { it.id == "alice" }.name)
        assertEquals("Dr. Alice Lin", state.segments.first { it.id == "s1" }.speakerName)

        // Self-only filter
        state = machine.toggleSelfOnlyFilter(state)
        assertEquals(1, state.filteredTranscript.size)
        assertEquals("me", state.filteredTranscript.first().speakerId)

        // Reset filter & search by translated text
        state = machine.selectSpeakerFilter(state, null)
        state = machine.updateSearchQuery(state, "16KB")
        assertEquals(1, state.filteredTranscript.size)
        assertEquals("s1", state.filteredTranscript.first().id)

        // Export preview generation
        state = machine.generateExportPreview(state, ExportFormat.SRT)
        assertEquals(ExportFormat.SRT, state.exportPreviewFormat)
        assertTrue(state.exportPreviewContent!!.contains("[Dr. Alice Lin] Check the 16KB ELF alignment."))
    }

    @Test
    fun voiceprintOnboardingAndProviderModalsFollowClosedLifecycle() {
        var state = machine.initialState()
        assertFalse(state.selfSpeaker.enrolled)

        state = machine.openVoiceprintModal(state)
        assertTrue(state.voiceprintModal.open)
        state = machine.startVoiceprintRecording(state)
        assertEquals(VoiceprintStage.RECORDING, state.voiceprintModal.stage)
        state = machine.updateVoiceprintProgress(state, 1500L, 0.42f)
        assertEquals(0.5f, state.voiceprintModal.progressFraction, 0.01f)

        state = machine.completeVoiceprintEnrollment(state, List(16) { 0.25f }, confidence = 0.96f)
        assertTrue(state.selfSpeaker.enrolled)
        assertEquals(VoiceprintStage.ENROLLED, state.voiceprintModal.stage)

        state = machine.resetVoiceprint(state)
        assertFalse(state.selfSpeaker.enrolled)
        state = machine.closeVoiceprintModal(state)
        assertFalse(state.voiceprintModal.open)

        // Provider modal rejects malformed non-demo URL, then succeeds on valid URL
        state = machine.openProviderModal(state)
        state = machine.updateProviderModal(state) {
            it.copy(draftProvider = ProviderKind.OPENAI_REALTIME, draftDaemonUrl = "not-a-url")
        }
        state = machine.applyProviderModal(state)
        assertTrue(state.providerModal.open)
        assertNotNull(state.providerModal.validationError)

        state = machine.updateProviderModal(state) {
            it.copy(draftDaemonUrl = "http://127.0.0.1:9488", draftStereoSplit = true)
        }
        state = machine.applyProviderModal(state)
        assertFalse(state.providerModal.open)
        assertEquals(ProviderKind.OPENAI_REALTIME, state.providerConfig.provider)
        assertEquals(ConnectionStatus.CONNECTING, state.connectionStatus)
        assertTrue(state.providerConfig.dualChannelStereoSplit)
    }

    @Test
    fun gazePinAndFaceBoxAssistUpdateSpeakerAnchors() {
        var state = machine.initialState()
        state = machine.setViewerYaw(state, 20f)
        state = machine.pinSpeakerAtCurrentGaze(state, "alice", distanceM = 1.8f, worldAnchorUuid = "uuid-123")
        val pinnedAlice = state.speakers.first { it.id == "alice" }
        assertTrue(pinnedAlice.anchor.pinned)
        assertEquals(20f, pinnedAlice.anchor.azimuthDeg, 0.01f)
        assertEquals("uuid-123", pinnedAlice.anchor.worldAnchorUuid)

        // Face-box assist does NOT override a pinned speaker, but moves an unpinned speaker
        state = machine.toggleFaceBoxAssist(state)
        val box = NormalizedFaceBox(left = 0.25f, top = 0.25f, right = 0.45f, bottom = 0.50f)
        state = machine.applyFaceBoxToSpeaker(state, "alice", box)
        assertEquals(20f, state.speakers.first { it.id == "alice" }.anchor.azimuthDeg, 0.01f)

        state = machine.applyFaceBoxToSpeaker(state, "kenji", box)
        val movedKenji = state.speakers.first { it.id == "kenji" }
        assertFalse(movedKenji.anchor.pinned)
        assertTrue(movedKenji.anchor.azimuthDeg != 14f)
    }
}
