package dev.holovoice.xr

import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.model.OnDeviceModelStatus
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.TranslationBackend
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.ui.micLevelFraction
import dev.holovoice.xr.state.HoloVoiceController
import dev.holovoice.xr.state.CaptionStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionStateMachineTest {

    private val machine = CaptionStateMachine()

    @Test
    fun explicitStopKeepsTheVisibleLineMarkedUnconfirmedWithoutPublishingLiveHypotheses() {
        val tail = CaptionSegment("t-p", "t", "a", "Speaker A", false, "last words", startMs = 200, endMs = 800)
        val prior = tail.copy(id = "p", utteranceId = "p", text = "first sentence", isFinal = true, startMs = 0)
        val live = machine.ingestCaption(machine.ingestCaption(machine.initialState(), prior), tail)
        val stopped = machine.retainStoppedPartials(live)
        assertTrue(stopped.activePartialBySpeaker.isEmpty())
        assertEquals(stopped, machine.retainStoppedPartials(stopped))
        val retained = stopped.segments.last()
        assertFalse(retained.isFinal)
        assertTrue(retained.retainedAtStop)
        assertFalse(tail.text == retained.text)
        for (format in ExportFormat.values()) {
            assertFalse(machine.generateExportPreview(live, format).exportPreviewContent!!.contains("last words"))
            val text = machine.generateExportPreview(stopped, format).exportPreviewContent!!
            assertTrue(text.contains("first sentence"))
            assertTrue(text.contains(retained.text))
        }
    }

    @Test
    fun lateFinalReplacesStoppedDraftAcrossSpeakerReclassificationAndRejectsObsoletePartial() {
        val tail = CaptionSegment("t-p", "t", "provisional", "A", false, "last words", translation = "原译")
        val live = machine.ingestCaption(machine.initialState(), tail)
        val final = tail.copy(id = "t", speakerId = "confirmed", speakerName = "B", text = "last words confirmed",
            translation = null, isFinal = true)
        for (before in listOf(live, machine.retainStoppedPartials(live))) {
            val done = machine.ingestCaption(before, final)
            assertEquals(1, done.segments.size)
            assertEquals("confirmed", done.segments.single().speakerId)
            assertEquals("last words confirmed", done.segments.single().text)
            assertEquals("原译", done.segments.single().translation)
            assertFalse(done.segments.single().retainedAtStop)
            assertTrue(done.activePartialBySpeaker.isEmpty())
            assertEquals(done, machine.ingestCaption(done, tail))
            assertEquals(1, machine.ingestCaption(done, final).segments.size)
        }
    }

    @Test
    fun startingCaptionsWithDeniedPermissionRequestsItAndLeavesTheMicrophoneClosed() {
        val controller = HoloVoiceController()
        controller.onPermissionsUpdated(micGranted = false, cameraGranted = false)
        var requests = 0
        controller.startCaptions {
            requests++
            true
        }
        controller.onMicrophonePermissionResult(false)
        assertEquals(1, requests)
        assertEquals(ConnectionStatus.PERMISSION_REQUIRED, controller.state.value.connectionStatus)
        assertFalse(controller.state.value.sessionRequested)
        assertFalse(controller.state.value.micStreaming)
    }

    @Test
    fun silentAndFailedEnrollmentClearTheLiveLevelWithoutEndingPhoneCaptions() {
        val phone = machine.initialState().copy(
            activeComputeTier = ComputeTier.PHONE_COMPANION,
            sessionRequested = true,
            phoneCompanionConnected = true,
            phoneAudioReceived = true,
        )
        val recording = machine.startVoiceprintRecording(phone)
        val silent = machine.updateVoiceprintProgress(recording, 0L, 0f, false)
        assertEquals(listOf(0f), silent.voiceprintModal.waveformSamples)
        val failed = machine.failVoiceprintEnrollment(silent, "Headset microphone unavailable")
        assertEquals(VoiceprintStage.IDLE, failed.voiceprintModal.stage)
        assertTrue(failed.voiceprintModal.waveformSamples.isEmpty())
        assertTrue(failed.sessionRequested && failed.phoneCompanionConnected && failed.phoneAudioReceived)
        assertFalse(failed.micStreaming)
    }

    @Test
    fun microphoneMeterShowsSilenceAndTracksMeasuredRms() {
        assertEquals(0f, micLevelFraction(0f), 0f)
        assertEquals(0f, micLevelFraction(Float.NaN), 0f)
        assertTrue(micLevelFraction(0.1f) > micLevelFraction(0.01f))
        assertEquals(1f, micLevelFraction(1f), 0f)
    }

    @Test
    fun modelFilesAndPermissionDoNotMarkTheMicrophoneOrNativeEngineReady() {
        val filesFound = machine.updateModelStatus(machine.initialState(), OnDeviceModelStatus(ready = true))
        val granted = machine.updatePermissions(filesFound, micGranted = true, cameraGranted = false)
        val settings = machine.applyProviderModal(machine.openProviderModal(granted))
        assertFalse(settings.sessionRequested)
        assertFalse(settings.micStreaming)
        assertFalse(settings.providerReadiness.onDevice)
        assertEquals(ConnectionStatus.IDLE, settings.connectionStatus)
    }

    @Test
    fun initialStateContainsOnlySelfWithZeroDemoSpeakers() {
        val state = machine.initialState()
        assertEquals(1, state.speakers.size)
        assertEquals("me", state.speakers.first().id)
        assertTrue(state.speakers.first().isSelf)
        assertTrue(state.activeInterlocutors.isEmpty())
        assertTrue(state.segments.isEmpty())
        assertEquals(ComputeTier.ON_DEVICE_OFFLINE, state.activeComputeTier)
    }

    @Test
    fun partialUpdatesThenLocksFinalAndAttachesAsyncTranslation() {
        var state = machine.initialState()
        val partial = CaptionSegment(
            id = "u1-p",
            utteranceId = "u1",
            speakerId = "speaker-1",
            speakerName = "Speaker 1",
            isSelf = false,
            text = "Hello spatial",
            lang = "en",
            isFinal = false,
            startMs = 1000L,
            endMs = 1500L,
        )
        state = machine.ingestCaption(state, partial)
        assertEquals("Hello spatial", state.latestCaptionForSpeaker("speaker-1")?.text)
        assertFalse(state.latestCaptionForSpeaker("speaker-1")!!.isFinal)
        assertEquals(0, state.segments.size)

        // Clause-prefix partial translation attaches cleanly
        state = machine.attachTranslation(state, "u1", "你好，空间", "zh", isPartial = true)
        assertEquals("你好，空间", state.latestCaptionForSpeaker("speaker-1")?.translation)

        val locked = partial.copy(
            id = "u1",
            text = "Hello spatial world.",
            translation = null,
            isFinal = true,
            endMs = 2400L,
        )
        state = machine.ingestCaption(state, locked)
        assertNull(state.activePartialBySpeaker["speaker-1"])
        assertEquals(1, state.segments.size)
        // Preserves prior live partial translation until final translation arrives
        assertEquals("你好，空间", state.segments.first().translation)

        state = machine.attachTranslation(state, "u1", "你好，空间世界。", "zh", isPartial = false)
        assertEquals("你好，空间世界。", state.segments.first().translation)
        assertFalse(state.segments.first().translatedPartial)

        // Duplicate final for same utterance updates in-place instead of duplicating
        val revised = locked.copy(text = "Hello spatial world!", translation = "你好，空间世界！")
        state = machine.ingestCaption(state, revised)
        assertEquals(1, state.segments.size)
        assertEquals("Hello spatial world!", state.segments.first().text)
    }

    @Test
    fun modeSwitchingPreservesCaptionsAndResetsGalgameBacklog() {
        var state = machine.initialState()
        state = machine.ingestCaption(
            state,
            CaptionSegment(
                id = "c1",
                utteranceId = "c1",
                speakerId = "me",
                speakerName = "Me",
                isSelf = true,
                text = "Testing live mode switch.",
                translation = "正在测试实时模式切换。",
                isFinal = true,
                startMs = 1000L,
                endMs = 2500L,
            ),
        )
        state = machine.switchMode(state, DisplayMode.GALGAME_VN)
        state = machine.toggleGalgameBacklog(state)
        assertEquals(DisplayMode.GALGAME_VN, state.displayMode)
        assertTrue(state.galgameBacklogOpen)

        state = machine.switchMode(state, DisplayMode.FEISHU_CALM)
        assertEquals(DisplayMode.FEISHU_CALM, state.displayMode)
        assertFalse(state.galgameBacklogOpen)
        assertEquals(1, state.segments.size)
    }

    @Test
    fun feishuTranscriptSearchFilterQuickRenameAndExport() {
        var state = machine.initialState()
        state = machine.ingestCaption(
            state,
            CaptionSegment(
                id = "s1",
                utteranceId = "s1",
                speakerId = "speaker-1",
                speakerName = "Speaker 1",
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

        // 1-pinch rename ("记住声音 = 张三") updates speaker profile & transcript retroactively
        state = machine.renameSpeakerDirect(state, "speaker-1", "张三")
        assertEquals("张三", state.speakers.first { it.id == "speaker-1" }.name)
        assertEquals("张三", state.segments.first { it.id == "s1" }.speakerName)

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
        assertTrue(state.exportPreviewContent!!.contains("张三: Check the 16KB ELF alignment."))
    }

    @Test
    fun vadGatedVoiceprintEnrollmentAndProviderModalsFollowStrictLifecycle() {
        var state = machine.initialState()
        assertFalse(state.selfSpeaker.enrolled)

        state = machine.openVoiceprintModal(state)
        assertTrue(state.voiceprintModal.open)
        state = machine.startVoiceprintRecording(state)
        assertEquals(VoiceprintStage.RECORDING, state.voiceprintModal.stage)

        // Progress tracks ONLY real VAD-gated voiced speech (>= 2500ms)
        state = machine.updateVoiceprintProgress(state, voicedDurationMs = 1250L, rms = 0.24f, vadActive = true)
        assertEquals(0.5f, state.voiceprintModal.progressFraction, 0.01f)
        assertTrue(state.voiceprintModal.vadActive)

        val vec192 = List(192) { if (it == 0) 1f else 0f }
        state = machine.completeVoiceprintEnrollment(state, vec192, confidence = 0.96f)
        assertTrue(state.selfSpeaker.enrolled)
        assertEquals(192, state.selfSpeaker.voiceprintVector.size)
        assertEquals(VoiceprintStage.ENROLLED, state.voiceprintModal.stage)

        state = machine.resetVoiceprint(state)
        assertFalse(state.selfSpeaker.enrolled)
        assertTrue(state.selfSpeaker.voiceprintVector.isEmpty())
        state = machine.closeVoiceprintModal(state)
        assertFalse(state.voiceprintModal.open)

        // Provider modal rejects malformed URL for Mac LAN, then succeeds cleanly
        state = machine.openProviderModal(state)
        state = machine.updateProviderModal(state) {
            it.copy(draftProvider = ProviderKind.MAC_LAN_DAEMON, draftDaemonUrl = "not-a-url")
        }
        state = machine.applyProviderModal(state)
        assertTrue(state.providerModal.open)
        assertNotNull(state.providerModal.validationError)

        state = machine.updateProviderModal(state) {
            it.copy(
                draftDaemonUrl = "http://127.0.0.1:9488",
                draftStereoSplit = true,
                draftAudioSourceMode = AudioSourceMode.CAMCORDER,
                draftTranslationBackend = TranslationBackend.LOCAL_LLM,
            )
        }
        state = machine.applyProviderModal(state)
        assertFalse(state.providerModal.open)
        assertEquals(ProviderKind.MAC_LAN_DAEMON, state.providerConfig.provider)
        assertEquals(ComputeTier.MAC_LAN, state.activeComputeTier)
        assertEquals(AudioSourceMode.CAMCORDER, state.audioSourceMode)
        assertEquals(ConnectionStatus.CONNECTING, state.connectionStatus)
        assertTrue(state.providerConfig.dualChannelStereoSplit)
    }

    @Test
    fun gazePinRadialSeatAndFaceTrackRespectPinnedAnchors() {
        var state = machine.initialState()
        state = machine.ingestCaption(
            state,
            CaptionSegment(
                id = "a1",
                utteranceId = "a1",
                speakerId = "speaker-1",
                speakerName = "Speaker 1",
                isSelf = false,
                text = "Sitting on the left.",
                isFinal = true,
                startMs = 100L,
                endMs = 900L,
            ),
        )
        state = machine.ingestCaption(
            state,
            CaptionSegment(
                id = "a2",
                utteranceId = "a2",
                speakerId = "speaker-2",
                speakerName = "Speaker 2",
                isSelf = false,
                text = "Sitting on the right.",
                isFinal = true,
                startMs = 1000L,
                endMs = 2000L,
            ),
        )

        state = machine.updateHeadPose(state, yawDeg = 20f, pitchDeg = -4f)
        state = machine.pinSpeakerAtCurrentGaze(state, "speaker-1", distanceM = 1.8f, worldAnchorUuid = "uuid-123")
        val pinned = state.speakers.first { it.id == "speaker-1" }
        assertTrue(pinned.anchor.pinned)
        assertEquals(20f, pinned.anchor.azimuthDeg, 0.01f)
        assertEquals("uuid-123", pinned.anchor.worldAnchorUuid)

        // Tracked face anchor does NOT override a pinned speaker, but updates unpinned speaker-2
        val tracked = SpatialAnchor3D(azimuthDeg = -18f, elevationDeg = -3f, distanceM = 1.5f, faceTrackId = "face-7")
        state = machine.applyTrackedFaceAnchor(state, "speaker-1", tracked, "face-7")
        assertEquals(20f, state.speakers.first { it.id == "speaker-1" }.anchor.azimuthDeg, 0.01f)

        state = machine.applyTrackedFaceAnchor(state, "speaker-2", tracked, "face-7")
        assertEquals(-18f, state.speakers.first { it.id == "speaker-2" }.anchor.azimuthDeg, 0.01f)
        assertEquals("face-7", state.speakers.first { it.id == "speaker-2" }.anchor.faceTrackId)

        // Radial Seat Map (2 o'clock = +26 deg)
        state = machine.assignSpeakerSeat(state, "speaker-2", azimuthDeg = 26f, distanceM = 1.7f)
        val seated = state.speakers.first { it.id == "speaker-2" }
        assertTrue(seated.anchor.pinned)
        assertEquals(26f, seated.anchor.azimuthDeg, 0.01f)
        assertEquals("radial_seat", seated.anchor.anchorSource)

        // Unpinned speaker-2 via face box
        state = machine.unpinSpeaker(state, "speaker-2")
        val box = NormalizedFaceBox(left = 0.25f, top = 0.25f, right = 0.45f, bottom = 0.50f)
        state = machine.applyFaceBoxToSpeaker(state, "speaker-2", box)
        assertFalse(state.speakers.first { it.id == "speaker-2" }.anchor.pinned)
    }
}
