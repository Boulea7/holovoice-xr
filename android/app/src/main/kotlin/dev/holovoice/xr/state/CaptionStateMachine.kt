package dev.holovoice.xr.state

import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.ProviderReadiness
import dev.holovoice.xr.model.QuickReplyChoice
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import dev.holovoice.xr.model.SpeakerRole
import dev.holovoice.xr.model.VoiceprintOnboardingState
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import dev.holovoice.xr.spatial.SpatialAnchorEngine

/**
 * Immutable UI state for HoloVoice XR across all 3 spatial display modes and modals.
 */
data class HoloVoiceUiState(
    val displayMode: DisplayMode = DisplayMode.SPATIAL_MR,
    val connectionStatus: ConnectionStatus = ConnectionStatus.DEMO_LOCAL,
    val providerConfig: ProviderConfig = ProviderConfig(),
    val providerReadiness: ProviderReadiness = ProviderReadiness(demo = true),
    val speakers: List<SpeakerProfile> = SpeakerClusteringEngine.defaultCanonicalSpeakers(),
    val segments: List<CaptionSegment> = emptyList(),
    val activePartialBySpeaker: Map<String, CaptionSegment> = emptyMap(),
    val latestSpeakerId: String? = null,
    val viewerYawDeg: Float = 0f,
    val projections: Map<String, SpeakerProjection> = emptyMap(),
    val faceBoxAssistEnabled: Boolean = false,
    val micStreaming: Boolean = true,
    val micRmsLevel: Float = 0.08f,
    // Galgame / Visual Novel MR state
    val galgameBacklogOpen: Boolean = false,
    val quickReplyChoices: List<QuickReplyChoice> = defaultQuickReplies(),
    val rememberedQuickReplies: List<String> = emptyList(),
    // Feishu Calm Live-Captions & Transcript Drawer state
    val transcriptDrawerOpen: Boolean = true,
    val searchQuery: String = "",
    val selectedSpeakerFilterId: String? = null,
    val selfOnlyFilter: Boolean = false,
    val renameSpeakerId: String? = null,
    val renameDraft: String = "",
    val exportPreviewFormat: ExportFormat? = null,
    val exportPreviewContent: String? = null,
    // Modals (full CE-011 open -> act -> feedback -> close lifecycle)
    val voiceprintModal: VoiceprintOnboardingState = VoiceprintOnboardingState(),
    val providerModal: ProviderModalState = ProviderModalState(),
    val statusBanner: String? = null,
) {
    val activeInterlocutors: List<SpeakerProfile>
        get() = speakers.filter { !it.isSelf }

    val selfSpeaker: SpeakerProfile
        get() = speakers.firstOrNull { it.isSelf }
            ?: SpeakerClusteringEngine.defaultCanonicalSpeakers().first()

    /**
     * Most recent caption segment for a given speaker (rolling partial takes precedence over locked final).
     */
    fun latestCaptionForSpeaker(speakerId: String): CaptionSegment? =
        activePartialBySpeaker[speakerId] ?: segments.lastOrNull { it.speakerId == speakerId }

    /**
     * Most recent live caption across all speakers (used in Galgame HUD and Feishu minimal bar).
     */
    val headlineCaption: CaptionSegment?
        get() {
            val activeSpeaker = latestSpeakerId
            if (activeSpeaker != null) {
                activePartialBySpeaker[activeSpeaker]?.let { return it }
            }
            activePartialBySpeaker.values.maxByOrNull { it.endMs.coerceAtLeast(it.startMs) }?.let { return it }
            return segments.lastOrNull()
        }

    /**
     * Filtered & searched speaker-grouped meeting transcript segments for Feishu Calm Drawer.
     */
    val filteredTranscript: List<CaptionSegment>
        get() {
            val q = searchQuery.trim().lowercase()
            return segments.filter { seg ->
                val matchesSelf = !selfOnlyFilter || seg.isSelf
                val matchesSpeaker = selectedSpeakerFilterId == null || seg.speakerId == selectedSpeakerFilterId
                val matchesQuery = q.isEmpty() ||
                    seg.text.lowercase().contains(q) ||
                    seg.speakerName.lowercase().contains(q) ||
                    (seg.translation?.lowercase()?.contains(q) == true)
                matchesSelf && matchesSpeaker && matchesQuery
            }
        }

    companion object {
        fun defaultQuickReplies(): List<QuickReplyChoice> = listOf(
            QuickReplyChoice(
                id = "qr-confirm",
                label = "Confirm 16KB & Audio",
                replyText = "Confirmed — arm64 16KB alignment and spatial anchoring look crisp.",
                translation = "已确认，arm64 16KB 页对齐与空间锚点都很稳。",
                tone = "confident",
            ),
            QuickReplyChoice(
                id = "qr-translate",
                label = "Ask for Japanese recap",
                replyText = "Kenji, could you recap the latency budget in Japanese too?",
                translation = "健司，可以把延迟预算再用日语复述一下吗？",
                tone = "curious",
            ),
            QuickReplyChoice(
                id = "qr-pin",
                label = "Pin around table",
                replyText = "Let's pin everyone's captions right below eye level for the demo.",
                translation = "我们把每个人的字幕都固定在视线下方，方便演示。",
                tone = "calm",
            ),
        )
    }
}

/**
 * Deterministic pure-Kotlin state reducer for HoloVoice XR.
 * Handles WS/REST events, partial->final locking, mode transitions, speaker operations,
 * 3D projection updates, Galgame quick-reply memory, and CE-011 modal lifecycles.
 */
class CaptionStateMachine(
    val clusteringEngine: SpeakerClusteringEngine = SpeakerClusteringEngine(),
    val anchorEngine: SpatialAnchorEngine = SpatialAnchorEngine(),
    private val maxStoredSegments: Int = 240,
) {
    fun initialState(): HoloVoiceUiState = recomputeProjections(HoloVoiceUiState())

    fun switchMode(state: HoloVoiceUiState, mode: DisplayMode): HoloVoiceUiState =
        state.copy(
            displayMode = mode,
            galgameBacklogOpen = if (mode == DisplayMode.GALGAME_VN) state.galgameBacklogOpen else false,
        )

    fun toggleBilingual(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(
            providerConfig = state.providerConfig.copy(
                bilingualEnabled = !state.providerConfig.bilingualEnabled,
            ),
        )

    fun toggleMicStreaming(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(micStreaming = !state.micStreaming)

    fun updateMicRms(state: HoloVoiceUiState, rms: Float): HoloVoiceUiState =
        state.copy(micRmsLevel = rms.coerceIn(0f, 1f))

    fun setViewerYaw(state: HoloVoiceUiState, yawDeg: Float): HoloVoiceUiState {
        val clamped = anchorEngine.normalizeAngleDeg(yawDeg).coerceIn(-75f, 75f)
        return recomputeProjections(state.copy(viewerYawDeg = clamped))
    }

    fun focusSpeakerInFov(state: HoloVoiceUiState, speakerId: String): HoloVoiceUiState {
        val speaker = state.speakers.firstOrNull { it.id == speakerId } ?: return state
        return setViewerYaw(state, speaker.anchor.azimuthDeg)
    }

    fun toggleFaceBoxAssist(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(faceBoxAssistEnabled = !state.faceBoxAssistEnabled)

    fun applyFaceBoxToSpeaker(
        state: HoloVoiceUiState,
        speakerId: String,
        faceBox: NormalizedFaceBox,
    ): HoloVoiceUiState {
        if (!state.faceBoxAssistEnabled) return state
        val newAnchor = anchorEngine.anchorFromFaceBox(faceBox, state.viewerYawDeg)
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId && !sp.anchor.pinned) sp.copy(anchor = newAnchor) else sp
        }
        return recomputeProjections(state.copy(speakers = updatedSpeakers))
    }

    fun pinSpeakerAtCurrentGaze(
        state: HoloVoiceUiState,
        speakerId: String,
        headPitchDeg: Float = -5f,
        distanceM: Float = 1.65f,
        worldAnchorUuid: String? = null,
    ): HoloVoiceUiState {
        val pinnedAnchor = anchorEngine.pinAtGaze(
            headYawDeg = state.viewerYawDeg,
            headPitchDeg = headPitchDeg,
            distanceM = distanceM,
            worldAnchorUuid = worldAnchorUuid,
        )
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId) sp.copy(anchor = pinnedAnchor) else sp
        }
        return recomputeProjections(
            state.copy(
                speakers = updatedSpeakers,
                statusBanner = "Pinned ${updatedSpeakers.firstOrNull { it.id == speakerId }?.name ?: speakerId} at ${pinnedAnchor.azimuthDeg.toInt()}° (${String.format(java.util.Locale.US, "%.1f", pinnedAnchor.distanceM)}m)",
            ),
        )
    }

    fun unpinSpeaker(state: HoloVoiceUiState, speakerId: String): HoloVoiceUiState {
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId) sp.copy(anchor = sp.anchor.copy(pinned = false, worldAnchorUuid = null)) else sp
        }
        return recomputeProjections(state.copy(speakers = updatedSpeakers))
    }

    fun applyServerEvent(state: HoloVoiceUiState, event: HoloVoiceProtocol.ServerEvent): HoloVoiceUiState =
        when (event) {
            is HoloVoiceProtocol.ServerEvent.Snapshot -> {
                val mergedSpeakers = if (event.speakers.isNotEmpty()) event.speakers else state.speakers
                val finalized = event.segments.filter { it.isFinal }.takeLast(maxStoredSegments)
                val partials = event.segments.filter { !it.isFinal }.associateBy { it.speakerId }
                recomputeProjections(
                    state.copy(
                        speakers = mergedSpeakers,
                        segments = finalized,
                        activePartialBySpeaker = partials,
                        providerConfig = state.providerConfig.copy(provider = event.provider),
                        latestSpeakerId = event.segments.lastOrNull()?.speakerId ?: state.latestSpeakerId,
                    ),
                )
            }

            is HoloVoiceProtocol.ServerEvent.CaptionUpdate -> ingestCaption(state, event.segment)

            is HoloVoiceProtocol.ServerEvent.SpeakerUpdated -> upsertSpeaker(state, event.speaker)

            is HoloVoiceProtocol.ServerEvent.ProviderStatus -> {
                val status = when (event.status.lowercase()) {
                    "demo" -> ConnectionStatus.DEMO_LOCAL
                    "error" -> ConnectionStatus.ERROR
                    "reconnecting" -> ConnectionStatus.RECONNECTING
                    else -> ConnectionStatus.CONNECTED
                }
                state.copy(
                    connectionStatus = status,
                    providerConfig = state.providerConfig.copy(provider = event.provider),
                    statusBanner = event.message ?: state.statusBanner,
                )
            }

            is HoloVoiceProtocol.ServerEvent.Pong,
            is HoloVoiceProtocol.ServerEvent.Unknown,
            -> state
        }

    /**
     * Ingests a rolling partial hypothesis or crisp locked final caption segment.
     */
    fun ingestCaption(state: HoloVoiceUiState, rawSegment: CaptionSegment): HoloVoiceUiState {
        // Ensure speaker exists in registry and apply canonical name if locally renamed
        val existingSpeaker = state.speakers.firstOrNull { it.id == rawSegment.speakerId }
        val resolvedName = existingSpeaker?.name ?: rawSegment.speakerName
        val resolvedSelf = existingSpeaker?.isSelf ?: rawSegment.isSelf

        val segment = rawSegment.copy(
            speakerName = resolvedName,
            isSelf = resolvedSelf,
        )

        val updatedSpeakers = if (existingSpeaker == null) {
            val assignedColor = clusteringEngine.colorForSpeaker(segment.speakerId, state.speakers.size)
            val defaultAzimuth = if (resolvedSelf) 0f else ((state.speakers.size * 22 - 30).toFloat()).coerceIn(-48f, 48f)
            val newAnchor = segment.anchor ?: SpatialAnchor3D(
                azimuthDeg = defaultAzimuth,
                elevationDeg = -4f,
                distanceM = 1.75f,
            )
            state.speakers.map { it.copy(active = false) } + SpeakerProfile(
                id = segment.speakerId,
                name = resolvedName,
                role = if (resolvedSelf) SpeakerRole.SELF else SpeakerRole.INTERLOCUTOR,
                colorHex = assignedColor,
                confidence = segment.confidence,
                anchor = newAnchor,
                active = true,
                lastSpokeMs = segment.endMs.coerceAtLeast(segment.startMs),
            )
        } else {
            state.speakers.map { sp ->
                if (sp.id == segment.speakerId) {
                    val anchorToUse = if (sp.anchor.pinned || segment.anchor == null) sp.anchor else segment.anchor
                    sp.copy(
                        active = true,
                        confidence = segment.confidence,
                        anchor = anchorToUse,
                        lastSpokeMs = segment.endMs.coerceAtLeast(segment.startMs),
                    )
                } else {
                    sp.copy(active = false)
                }
            }
        }

        val nextPartials = state.activePartialBySpeaker.toMutableMap()
        val nextSegments = state.segments.toMutableList()

        if (segment.isFinal) {
            nextPartials.remove(segment.speakerId)
            val existingIdx = nextSegments.indexOfLast { it.utteranceId == segment.utteranceId }
            if (existingIdx >= 0) {
                nextSegments[existingIdx] = segment
            } else {
                nextSegments.add(segment)
            }
        } else {
            nextPartials[segment.speakerId] = segment
        }

        return recomputeProjections(
            state.copy(
                speakers = updatedSpeakers,
                segments = nextSegments.takeLast(maxStoredSegments),
                activePartialBySpeaker = nextPartials,
                latestSpeakerId = segment.speakerId,
            ),
        )
    }

    fun upsertSpeaker(state: HoloVoiceUiState, speaker: SpeakerProfile): HoloVoiceUiState {
        val exists = state.speakers.any { it.id == speaker.id }
        val updatedSpeakers = if (exists) {
            state.speakers.map { existing ->
                if (existing.id == speaker.id) {
                    speaker.copy(
                        voiceprintVector = if (speaker.voiceprintVector.isEmpty()) existing.voiceprintVector else speaker.voiceprintVector,
                    )
                } else {
                    existing
                }
            }
        } else {
            state.speakers + speaker
        }
        val updatedSegments = state.segments.map { seg ->
            if (seg.speakerId == speaker.id) seg.copy(speakerName = speaker.name, isSelf = speaker.isSelf) else seg
        }
        return recomputeProjections(
            state.copy(
                speakers = updatedSpeakers,
                segments = updatedSegments,
            ),
        )
    }

    // ---- Galgame Mode Helpers ----

    fun toggleGalgameBacklog(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(galgameBacklogOpen = !state.galgameBacklogOpen)

    fun selectQuickReply(
        state: HoloVoiceUiState,
        choice: QuickReplyChoice,
        nowMs: Long,
    ): HoloVoiceUiState {
        val self = state.selfSpeaker
        val segment = CaptionSegment(
            id = "self-reply-$nowMs",
            utteranceId = "self-reply-$nowMs",
            speakerId = self.id,
            speakerName = self.name,
            isSelf = true,
            text = choice.replyText,
            translation = choice.translation,
            lang = "en",
            targetLang = state.providerConfig.targetLang,
            isFinal = true,
            confidence = 0.99f,
            emotion = choice.tone,
            startMs = nowMs,
            endMs = nowMs + 2200L,
            anchor = self.anchor,
        )
        val memory = (listOf(choice.label) + state.rememberedQuickReplies.filterNot { it == choice.label }).take(6)
        return ingestCaption(state.copy(rememberedQuickReplies = memory), segment)
    }

    // ---- Feishu Calm Transcript Drawer Helpers ----

    fun toggleTranscriptDrawer(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(transcriptDrawerOpen = !state.transcriptDrawerOpen)

    fun updateSearchQuery(state: HoloVoiceUiState, query: String): HoloVoiceUiState =
        state.copy(searchQuery = query)

    fun selectSpeakerFilter(state: HoloVoiceUiState, speakerId: String?): HoloVoiceUiState =
        state.copy(selectedSpeakerFilterId = speakerId, selfOnlyFilter = false)

    fun toggleSelfOnlyFilter(state: HoloVoiceUiState): HoloVoiceUiState {
        val nextSelfOnly = !state.selfOnlyFilter
        return state.copy(
            selfOnlyFilter = nextSelfOnly,
            selectedSpeakerFilterId = if (nextSelfOnly) null else state.selectedSpeakerFilterId,
        )
    }

    fun openRenameSpeaker(state: HoloVoiceUiState, speakerId: String): HoloVoiceUiState {
        val currentName = state.speakers.firstOrNull { it.id == speakerId }?.name ?: return state
        return state.copy(renameSpeakerId = speakerId, renameDraft = currentName)
    }

    fun updateRenameDraft(state: HoloVoiceUiState, draft: String): HoloVoiceUiState =
        state.copy(renameDraft = draft)

    fun commitRenameSpeaker(state: HoloVoiceUiState): HoloVoiceUiState {
        val targetId = state.renameSpeakerId ?: return state
        val cleaned = state.renameDraft.trim()
        if (cleaned.isEmpty()) return state.copy(renameSpeakerId = null, renameDraft = "")
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == targetId) sp.copy(name = cleaned) else sp
        }
        val updatedSegments = state.segments.map { seg ->
            if (seg.speakerId == targetId) seg.copy(speakerName = cleaned) else seg
        }
        val updatedPartials = state.activePartialBySpeaker.mapValues { (k, seg) ->
            if (k == targetId) seg.copy(speakerName = cleaned) else seg
        }
        return state.copy(
            speakers = updatedSpeakers,
            segments = updatedSegments,
            activePartialBySpeaker = updatedPartials,
            renameSpeakerId = null,
            renameDraft = "",
            statusBanner = "Renamed speaker to $cleaned",
        )
    }

    fun cancelRenameSpeaker(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(renameSpeakerId = null, renameDraft = "")

    fun generateExportPreview(state: HoloVoiceUiState, format: ExportFormat): HoloVoiceUiState {
        val content = TranscriptFormatter.format(
            segments = state.filteredTranscript,
            format = format,
            includeTranslation = state.providerConfig.bilingualEnabled,
        )
        return state.copy(
            exportPreviewFormat = format,
            exportPreviewContent = content,
        )
    }

    fun closeExportPreview(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(exportPreviewFormat = null, exportPreviewContent = null)

    // ---- 3-Second Voiceprint Onboarding Modal (CE-011) ----

    fun openVoiceprintModal(state: HoloVoiceUiState): HoloVoiceUiState {
        val alreadyEnrolled = state.selfSpeaker.enrolled
        return state.copy(
            voiceprintModal = VoiceprintOnboardingState(
                open = true,
                stage = if (alreadyEnrolled) VoiceprintStage.ENROLLED else VoiceprintStage.IDLE,
                enrolledConfidence = if (alreadyEnrolled) state.selfSpeaker.confidence else 0f,
            ),
            providerModal = state.providerModal.copy(open = false),
        )
    }

    fun startVoiceprintRecording(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(
            voiceprintModal = state.voiceprintModal.copy(
                open = true,
                stage = VoiceprintStage.RECORDING,
                elapsedMs = 0L,
                waveformSamples = emptyList(),
                errorMessage = null,
            ),
        )

    fun updateVoiceprintProgress(state: HoloVoiceUiState, elapsedMs: Long, rms: Float): HoloVoiceUiState {
        val current = state.voiceprintModal
        if (current.stage != VoiceprintStage.RECORDING) return state
        val samples = (current.waveformSamples + rms.coerceIn(0.05f, 1f)).takeLast(24)
        return state.copy(
            voiceprintModal = current.copy(
                elapsedMs = elapsedMs.coerceAtMost(current.targetDurationMs),
                currentRms = rms.coerceIn(0f, 1f),
                waveformSamples = samples,
            ),
        )
    }

    fun completeVoiceprintEnrollment(
        state: HoloVoiceUiState,
        embedding: List<Float>,
        confidence: Float = 0.97f,
    ): HoloVoiceUiState {
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.isSelf) {
                sp.copy(
                    enrolled = true,
                    confidence = confidence.coerceIn(0.75f, 0.99f),
                    voiceprintVector = embedding,
                )
            } else {
                sp
            }
        }
        return state.copy(
            speakers = updatedSpeakers,
            voiceprintModal = state.voiceprintModal.copy(
                stage = VoiceprintStage.ENROLLED,
                elapsedMs = state.voiceprintModal.targetDurationMs,
                enrolledConfidence = confidence.coerceIn(0.75f, 0.99f),
            ),
            statusBanner = "My Voice enrolled (${(confidence * 100).toInt()}% confidence)",
        )
    }

    fun resetVoiceprint(state: HoloVoiceUiState): HoloVoiceUiState {
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.isSelf) sp.copy(enrolled = false, voiceprintVector = emptyList()) else sp
        }
        return state.copy(
            speakers = updatedSpeakers,
            voiceprintModal = VoiceprintOnboardingState(open = true, stage = VoiceprintStage.IDLE),
            statusBanner = "Self voiceprint cleared",
        )
    }

    fun closeVoiceprintModal(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(voiceprintModal = state.voiceprintModal.copy(open = false))

    // ---- Provider & Audio Settings Modal (CE-011) ----

    fun openProviderModal(state: HoloVoiceUiState): HoloVoiceUiState {
        val cfg = state.providerConfig
        return state.copy(
            providerModal = ProviderModalState(
                open = true,
                draftDaemonUrl = cfg.daemonUrl,
                draftProvider = cfg.provider,
                draftTargetLang = cfg.targetLang,
                draftBilingual = cfg.bilingualEnabled,
                draftStereoSplit = cfg.dualChannelStereoSplit,
                draftPairingToken = cfg.pairingToken,
                validationError = null,
            ),
            voiceprintModal = state.voiceprintModal.copy(open = false),
        )
    }

    fun updateProviderModal(
        state: HoloVoiceUiState,
        transform: (ProviderModalState) -> ProviderModalState,
    ): HoloVoiceUiState = state.copy(providerModal = transform(state.providerModal))

    fun applyProviderModal(state: HoloVoiceUiState): HoloVoiceUiState {
        val draft = state.providerModal
        val cleanedUrl = draft.draftDaemonUrl.trim().trimEnd('/')
        if (draft.draftProvider != ProviderKind.DEMO &&
            !(cleanedUrl.startsWith("http://") || cleanedUrl.startsWith("https://") || cleanedUrl.startsWith("ws://") || cleanedUrl.startsWith("wss://"))
        ) {
            return state.copy(
                providerModal = draft.copy(validationError = "Enter a valid http(s) or ws(s) daemon URL"),
            )
        }
        val nextConfig = state.providerConfig.copy(
            daemonUrl = cleanedUrl.ifEmpty { "http://127.0.0.1:9488" },
            provider = draft.draftProvider,
            targetLang = draft.draftTargetLang,
            bilingualEnabled = draft.draftBilingual,
            dualChannelStereoSplit = draft.draftStereoSplit,
            pairingToken = draft.draftPairingToken.trim(),
        )
        return state.copy(
            providerConfig = nextConfig,
            connectionStatus = if (draft.draftProvider == ProviderKind.DEMO) ConnectionStatus.DEMO_LOCAL else ConnectionStatus.CONNECTING,
            providerModal = draft.copy(open = false, validationError = null),
            statusBanner = "Provider switched to ${draft.draftProvider.displayName}",
        )
    }

    fun closeProviderModal(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(providerModal = state.providerModal.copy(open = false, validationError = null))

    fun dismissBanner(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(statusBanner = null)

    fun recomputeProjections(state: HoloVoiceUiState): HoloVoiceUiState {
        val projected = state.speakers.associate { sp ->
            sp.id to anchorEngine.projectSpeaker(sp, state.viewerYawDeg)
        }
        return state.copy(projections = projected)
    }
}
