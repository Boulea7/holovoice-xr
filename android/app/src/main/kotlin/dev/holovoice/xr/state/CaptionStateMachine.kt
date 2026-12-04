package dev.holovoice.xr.state

import dev.holovoice.xr.audio.MicStatus
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.export.ExportSaveState
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DiscoveredDaemon
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.OnDeviceModelStatus
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.ProviderReadiness
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import dev.holovoice.xr.model.SpeakerRole
import dev.holovoice.xr.model.VoiceprintOnboardingState
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import dev.holovoice.xr.spatial.SpatialAnchorEngine
import java.util.Locale

/**
 * Immutable UI state for HoloVoice XR across all 3 spatial display modes, 4 compute tiers,
 * real permission/model readiness, VAD telemetry, and modals.
 *
 * ZERO demo speakers (no Alice/Kenji/Mina) and ZERO hardcoded quick-reply scripts.
 */
data class HoloVoiceUiState(
    val displayMode: DisplayMode = DisplayMode.SPATIAL_MR,
    val connectionStatus: ConnectionStatus = ConnectionStatus.IDLE,
    val activeComputeTier: ComputeTier = ComputeTier.ON_DEVICE_OFFLINE,
    val providerConfig: ProviderConfig = ProviderConfig(),
    val providerReadiness: ProviderReadiness = ProviderReadiness(),
    val modelStatus: OnDeviceModelStatus = OnDeviceModelStatus(),
    val micPermissionGranted: Boolean = false,
    val cameraPermissionGranted: Boolean = false,
    val audioSourceMode: AudioSourceMode = AudioSourceMode.UNPROCESSED,
    val discoveredDaemons: List<DiscoveredDaemon> = emptyList(),
    val phoneCompanionConnected: Boolean = false,
    val phoneAudioReceived: Boolean = false,
    val optionsOpen: Boolean = false,
    val phoneCompanionEndpoint: String? = null,
    val phoneCompanionPairingUrl: String? = null,
    // T13 QR trust state: resolved LAN base, same-subnet hint and reachability classification.
    val pairingQr: PairingQrState = PairingQrState(),
    val translatorReachable: Boolean = false,
    val translatorStatusDetail: String = RuntimeStrings.translatorChecking(),
    val vadActive: Boolean = false,
    val vadEnergy: Float = 0f,
    val vadTimestampMs: Long = 0L,
    val speakers: List<SpeakerProfile> = listOf(SpeakerClusteringEngine.defaultSelfSpeaker()),
    val segments: List<CaptionSegment> = emptyList(),
    val activePartialBySpeaker: Map<String, CaptionSegment> = emptyMap(),
    val latestSpeakerId: String? = null,
    val viewerYawDeg: Float = 0f,
    val viewerPitchDeg: Float = 0f,
    val projections: Map<String, SpeakerProjection> = emptyMap(),
    val faceBoxAssistEnabled: Boolean = true,
    val sessionRequested: Boolean = false,
    val loadingModels: Boolean = false,
    val micStreaming: Boolean = false,
    val micRmsLevel: Float = 0f,
    // T14 microphone occupancy/focus/coexistence status for the main-chrome mic capsule.
    val micStatus: MicStatus = MicStatus(),
    // T17 explicit recognition language + hotword/terminology vocabulary (persisted by A store).
    val recognition: RecognitionPreferences = RecognitionPreferences(),
    // Galgame / Visual Novel MR state
    val galgameBacklogOpen: Boolean = false,
    // Feishu Calm Live-Captions & Transcript Drawer state
    val transcriptDrawerOpen: Boolean = true,
    val searchQuery: String = "",
    val selectedSpeakerFilterId: String? = null,
    val selfOnlyFilter: Boolean = false,
    val renameSpeakerId: String? = null,
    val renameDraft: String = "",
    val exportPreviewFormat: ExportFormat? = null,
    val exportPreviewContent: String? = null,
    val exportSaveState: ExportSaveState = ExportSaveState.READY,
    // Modals (full open -> act -> feedback -> close lifecycle)
    val voiceprintModal: VoiceprintOnboardingState = VoiceprintOnboardingState(),
    val providerModal: ProviderModalState = ProviderModalState(),
    val statusBanner: String? = null,
    // T09 first-launch three-step guide (mic -> optional camera/face -> ready)
    val onboarding: OnboardingGuideState = OnboardingGuideState(),
    // T11 caption appearance & accessibility (font/opacity/contrast/line-spacing/motion/palette)
    val appearance: dev.holovoice.xr.ui.CaptionAppearanceSettings =
        dev.holovoice.xr.ui.CaptionAppearanceSettings(),
    // T16 pinned quotes live in controller state and are persisted by BookmarkStore.
    val bookmarks: List<Bookmark> = emptyList(),
) {
    val onDeviceModelsReady: Boolean get() = modelStatus.ready
    val missingModels: List<String> get() = modelStatus.missingFiles

    /** Segment ids currently pinned; used by the galgame frame, backlog rows and export markers. */
    val bookmarkedSegmentIds: Set<String> get() = bookmarks.mapTo(HashSet()) { it.segmentId }

    val activeInterlocutors: List<SpeakerProfile>
        get() = speakers.filter { !it.isSelf }

    val selfSpeaker: SpeakerProfile
        get() = speakers.firstOrNull { it.isSelf }
            ?: SpeakerClusteringEngine.defaultSelfSpeaker()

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
}

/**
 * Deterministic pure-Kotlin state reducer for HoloVoice XR.
 * Handles real ASR events, partial->final locking, decoupled translation attachment,
 * multi-mode 3D speaker anchoring, permissions/model readiness, and modal lifecycles.
 */
class CaptionStateMachine(
    val clusteringEngine: SpeakerClusteringEngine = SpeakerClusteringEngine(),
    val anchorEngine: SpatialAnchorEngine = SpatialAnchorEngine(),
    private val maxStoredSegments: Int = 360,
) {
    fun initialState(
        initialSpeakers: List<SpeakerProfile> = listOf(SpeakerClusteringEngine.defaultSelfSpeaker()),
    ): HoloVoiceUiState {
        val safeSpeakers = if (initialSpeakers.any { it.isSelf }) {
            initialSpeakers
        } else {
            listOf(SpeakerClusteringEngine.defaultSelfSpeaker()) + initialSpeakers
        }
        return recomputeProjections(HoloVoiceUiState(speakers = safeSpeakers))
    }

    fun switchMode(state: HoloVoiceUiState, mode: DisplayMode): HoloVoiceUiState =
        state.copy(
            displayMode = mode,
            optionsOpen = false,
            galgameBacklogOpen = if (mode == DisplayMode.GALGAME_VN) state.galgameBacklogOpen else false,
        )

    fun toggleBilingual(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(
            providerConfig = state.providerConfig.copy(
                bilingualEnabled = !state.providerConfig.bilingualEnabled,
            ),
        )

    fun setMicStreaming(state: HoloVoiceUiState, streaming: Boolean): HoloVoiceUiState =
        state.copy(micStreaming = streaming, micRmsLevel = if (streaming) state.micRmsLevel else 0f)

    fun toggleMicStreaming(state: HoloVoiceUiState): HoloVoiceUiState =
        setMicStreaming(state, !state.micStreaming)

    fun updateMicRms(state: HoloVoiceUiState, rms: Float): HoloVoiceUiState =
        state.copy(micRmsLevel = rms.coerceIn(0f, 1f))

    fun updateVadTelemetry(
        state: HoloVoiceUiState,
        active: Boolean,
        energy: Float,
        timestampMs: Long,
    ): HoloVoiceUiState = state.copy(
        vadActive = active,
        vadEnergy = energy.coerceIn(0f, 1f),
        vadTimestampMs = timestampMs,
    )

    fun updatePermissions(
        state: HoloVoiceUiState,
        micGranted: Boolean,
        cameraGranted: Boolean,
    ): HoloVoiceUiState {
        val nextStatus = when {
            !micGranted && state.activeComputeTier != ComputeTier.PHONE_COMPANION -> ConnectionStatus.PERMISSION_REQUIRED
            state.connectionStatus == ConnectionStatus.PERMISSION_REQUIRED -> ConnectionStatus.IDLE
            else -> state.connectionStatus
        }
        return state.copy(
            micPermissionGranted = micGranted,
            cameraPermissionGranted = cameraGranted,
            connectionStatus = nextStatus,
        )
    }

    fun updateModelStatus(state: HoloVoiceUiState, status: OnDeviceModelStatus): HoloVoiceUiState =
        state.copy(
            modelStatus = status,
            providerReadiness = state.providerReadiness.copy(onDevice = false),
        )

    fun updateDiscoveredDaemons(state: HoloVoiceUiState, daemons: List<DiscoveredDaemon>): HoloVoiceUiState =
        state.copy(discoveredDaemons = daemons)

    fun setAudioSourceMode(state: HoloVoiceUiState, mode: AudioSourceMode): HoloVoiceUiState =
        state.copy(
            audioSourceMode = mode,
            providerConfig = state.providerConfig.copy(audioSourceMode = mode),
        )

    fun setComputeTier(state: HoloVoiceUiState, tier: ComputeTier): HoloVoiceUiState {
        val nextProvider = when (tier) {
            ComputeTier.ON_DEVICE_OFFLINE -> ProviderKind.ON_DEVICE_SHERPA
            ComputeTier.MAC_LAN -> ProviderKind.MAC_LAN_DAEMON
            ComputeTier.PHONE_COMPANION -> ProviderKind.PHONE_COMPANION
            ComputeTier.CLOUD_REALTIME -> if (state.providerConfig.provider.tier == ComputeTier.CLOUD_REALTIME) {
                state.providerConfig.provider
            } else {
                ProviderKind.OPENAI_REALTIME
            }
        }
        return state.copy(
            activeComputeTier = tier,
            providerConfig = state.providerConfig.copy(provider = nextProvider),
        )
    }

    fun updateHeadPose(state: HoloVoiceUiState, yawDeg: Float, pitchDeg: Float): HoloVoiceUiState {
        val normYaw = anchorEngine.normalizeAngleDeg(yawDeg)
        val clampedPitch = pitchDeg.coerceIn(-60f, 60f)
        return recomputeProjections(state.copy(viewerYawDeg = normYaw, viewerPitchDeg = clampedPitch))
    }

    fun setViewerYaw(state: HoloVoiceUiState, yawDeg: Float): HoloVoiceUiState =
        updateHeadPose(state, yawDeg, state.viewerPitchDeg)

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
            .copy(anchorSource = "face_track")
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId && !sp.anchor.pinned) sp.copy(anchor = newAnchor) else sp
        }
        return recomputeProjections(state.copy(speakers = updatedSpeakers))
    }

    fun applyTrackedFaceAnchor(
        state: HoloVoiceUiState,
        speakerId: String,
        anchor: SpatialAnchor3D,
        faceTrackId: String? = null,
    ): HoloVoiceUiState {
        if (!state.faceBoxAssistEnabled) return state
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId && !sp.anchor.pinned) {
                sp.copy(
                    anchor = anchor.copy(
                        pinned = false,
                        anchorSource = "face_track",
                        faceTrackId = faceTrackId ?: anchor.faceTrackId,
                    ),
                )
            } else {
                sp
            }
        }
        return recomputeProjections(state.copy(speakers = updatedSpeakers))
    }

    fun pinSpeakerAtCurrentGaze(
        state: HoloVoiceUiState,
        speakerId: String,
        headYawDeg: Float = state.viewerYawDeg,
        headPitchDeg: Float = state.viewerPitchDeg,
        distanceM: Float = 1.65f,
        worldAnchorUuid: String? = null,
    ): HoloVoiceUiState {
        val pinnedAnchor = anchorEngine.pinAtGaze(
            headYawDeg = headYawDeg,
            headPitchDeg = headPitchDeg,
            distanceM = distanceM,
            worldAnchorUuid = worldAnchorUuid,
        ).copy(anchorSource = "gaze_pin")
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId) sp.copy(anchor = pinnedAnchor) else sp
        }
        val label = updatedSpeakers.firstOrNull { it.id == speakerId }?.name ?: speakerId
        return recomputeProjections(
            state.copy(
                speakers = updatedSpeakers,
                statusBanner = RuntimeStrings.pinnedSpeakerBanner(
                    name = label,
                    azimuthDeg = pinnedAnchor.azimuthDeg.toInt(),
                    distanceText = String.format(Locale.US, "%.1f", pinnedAnchor.distanceM),
                ),
            ),
        )
    }

    /**
     * Assigns a speaker to a radial meeting seat (e.g., 10 / 12 / 2 o'clock = -45° / 0° / +45°).
     */
    fun assignSpeakerSeat(
        state: HoloVoiceUiState,
        speakerId: String,
        azimuthDeg: Float,
        distanceM: Float = 1.65f,
    ): HoloVoiceUiState {
        val clampedDist = distanceM.coerceIn(1.0f, 3.5f)
        val normAz = anchorEngine.normalizeAngleDeg(azimuthDeg)
        val (x, y, z) = anchorEngine.sphericalToBillboardPosition(normAz, -4f, clampedDist)
        val seatAnchor = SpatialAnchor3D(
            azimuthDeg = normAz,
            elevationDeg = -4f,
            distanceM = clampedDist,
            pinned = true,
            x = x,
            y = y,
            z = z,
            anchorSource = "radial_seat",
        )
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId) sp.copy(anchor = seatAnchor) else sp
        }
        return recomputeProjections(state.copy(speakers = updatedSpeakers))
    }

    fun unpinSpeaker(state: HoloVoiceUiState, speakerId: String): HoloVoiceUiState {
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId) {
                sp.copy(anchor = sp.anchor.copy(pinned = false, worldAnchorUuid = null, anchorSource = "seat"))
            } else {
                sp
            }
        }
        return recomputeProjections(state.copy(speakers = updatedSpeakers))
    }

    fun applyServerEvent(state: HoloVoiceUiState, event: HoloVoiceProtocol.ServerEvent): HoloVoiceUiState =
        when (event) {
            is HoloVoiceProtocol.ServerEvent.Snapshot -> {
                val mergedSpeakers = mergeSpeakersPreservingLocalVectors(state.speakers, event.speakers)
                val finalized = event.segments.filter { it.isFinal }.takeLast(maxStoredSegments)
                val partials = event.segments.filter { !it.isFinal }.associateBy { it.speakerId }
                recomputeProjections(
                    state.copy(
                        speakers = mergedSpeakers,
                        segments = finalized,
                        activePartialBySpeaker = partials,
                        latestSpeakerId = event.segments.lastOrNull()?.speakerId ?: state.latestSpeakerId,
                    ),
                )
            }

            is HoloVoiceProtocol.ServerEvent.CaptionUpdate -> ingestCaption(state, event.segment)

            is HoloVoiceProtocol.ServerEvent.SpeakerUpdated -> upsertSpeaker(state, event.speaker)

            is HoloVoiceProtocol.ServerEvent.ProviderStatus -> {
                val status = when (event.status.lowercase()) {
                    "error" -> ConnectionStatus.ERROR
                    "reconnecting" -> ConnectionStatus.RECONNECTING
                    else -> ConnectionStatus.CONNECTED
                }
                state.copy(
                    connectionStatus = status,
                    statusBanner = event.message ?: state.statusBanner,
                )
            }

            is HoloVoiceProtocol.ServerEvent.ErrorEvent -> state.copy(
                statusBanner = event.message,
            )

            is HoloVoiceProtocol.ServerEvent.Pong,
            is HoloVoiceProtocol.ServerEvent.Unknown,
            -> state
        }

    /**
     * Ingests a rolling partial hypothesis or crisp locked final caption segment.
     */
    fun ingestCaption(state: HoloVoiceUiState, rawSegment: CaptionSegment): HoloVoiceUiState {
        val existingSpeaker = state.speakers.firstOrNull { it.id == rawSegment.speakerId }
        val resolvedName = existingSpeaker?.name ?: rawSegment.speakerName
        val resolvedSelf = existingSpeaker?.isSelf ?: rawSegment.isSelf

        val segment = rawSegment.copy(
            speakerName = resolvedName,
            isSelf = resolvedSelf,
        )

        val updatedSpeakers = if (existingSpeaker == null) {
            val interlocutorCount = state.speakers.count { !it.isSelf }
            val assignedColor = clusteringEngine.colorForSpeaker(segment.speakerId, interlocutorCount)
            val defaultAzimuth = if (resolvedSelf) 0f else seatAzimuthForIndex(interlocutorCount)
            val newAnchor = segment.anchor ?: run {
                val (x, y, z) = anchorEngine.sphericalToBillboardPosition(defaultAzimuth, -4f, 1.75f)
                SpatialAnchor3D(
                    azimuthDeg = defaultAzimuth,
                    elevationDeg = -4f,
                    distanceM = 1.75f,
                    x = x,
                    y = y,
                    z = z,
                    anchorSource = "auto_seat",
                )
            }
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
            // Preserve existing live partial translation until final translation arrives
            val matchingPartial = nextPartials.values.firstOrNull { it.utteranceId == segment.utteranceId }
            nextPartials.entries.removeAll { it.value.utteranceId == segment.utteranceId }
            val prevPartialTrans = matchingPartial?.translation ?: nextSegments.lastOrNull {
                it.retainedAtStop && it.utteranceId == segment.utteranceId
            }?.translation
            val mergedFinal = if (segment.translation.isNullOrBlank() && !prevPartialTrans.isNullOrBlank()) {
                segment.copy(translation = prevPartialTrans, translatedPartial = true)
            } else {
                segment
            }
            val existingIdx = nextSegments.indexOfLast { it.utteranceId == mergedFinal.utteranceId }
            if (existingIdx >= 0) {
                nextSegments[existingIdx] = mergedFinal
            } else {
                nextSegments.add(mergedFinal)
            }
        } else {
            if (nextSegments.any { it.isFinal && it.utteranceId == segment.utteranceId }) return state
            val prev = nextPartials[segment.speakerId]
            val mergedPartial = if (
                segment.translation.isNullOrBlank() &&
                prev != null &&
                prev.utteranceId == segment.utteranceId &&
                !prev.translation.isNullOrBlank()
            ) {
                segment.copy(translation = prev.translation, translatedPartial = true)
            } else {
                segment
            }
            nextPartials[segment.speakerId] = mergedPartial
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

    /**
     * Attaches an asynchronous real-time clause-prefix or final translation to its matching segment.
     */
    fun attachTranslation(
        state: HoloVoiceUiState,
        utteranceId: String,
        translation: String,
        targetLang: String,
        isPartial: Boolean,
    ): HoloVoiceUiState {
        if (translation.isBlank()) return state
        var changed = false

        val updatedPartials = state.activePartialBySpeaker.mapValues { (_, seg) ->
            if (seg.utteranceId == utteranceId) {
                changed = true
                seg.copy(translation = translation, targetLang = targetLang, translatedPartial = isPartial)
            } else {
                seg
            }
        }

        val updatedSegments = state.segments.map { seg ->
            if (seg.utteranceId == utteranceId) {
                changed = true
                seg.copy(translation = translation, targetLang = targetLang, translatedPartial = isPartial)
            } else {
                seg
            }
        }

        return if (changed) {
            state.copy(activePartialBySpeaker = updatedPartials, segments = updatedSegments)
        } else {
            state
        }
    }

    fun updateSpeakerCentroid(
        state: HoloVoiceUiState,
        speakerId: String,
        speakerName: String,
        centroid: List<Float>,
        isSelf: Boolean = false,
    ): HoloVoiceUiState {
        if (centroid.isEmpty()) return state
        val existing = state.speakers.firstOrNull { it.id == speakerId }
        return if (existing != null) {
            state.copy(
                speakers = state.speakers.map { sp ->
                    if (sp.id == speakerId) sp.copy(voiceprintVector = centroid) else sp
                },
            )
        } else {
            val interlocutorCount = state.speakers.count { !it.isSelf }
            val color = clusteringEngine.colorForSpeaker(speakerId, interlocutorCount)
            val az = if (isSelf) 0f else seatAzimuthForIndex(interlocutorCount)
            val (x, y, z) = anchorEngine.sphericalToBillboardPosition(az, -4f, 1.75f)
            val newSpeaker = SpeakerProfile(
                id = speakerId,
                name = speakerName,
                role = if (isSelf) SpeakerRole.SELF else SpeakerRole.INTERLOCUTOR,
                colorHex = color,
                enrolled = false,
                confidence = 0.80f,
                anchor = SpatialAnchor3D(azimuthDeg = az, elevationDeg = -4f, distanceM = 1.75f, x = x, y = y, z = z),
                voiceprintVector = centroid,
            )
            recomputeProjections(state.copy(speakers = state.speakers + newSpeaker))
        }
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

    /**
     * T16 — pin/unpin a caption turn. Pinning stores a self-contained [Bookmark] record so the
     * quote survives transcript trimming and process restart; toggling the same segment removes it.
     */
    fun toggleBookmark(
        state: HoloVoiceUiState,
        segment: CaptionSegment,
        nowMs: Long = System.currentTimeMillis(),
    ): HoloVoiceUiState {
        if (state.bookmarks.any { it.segmentId == segment.id }) {
            return state.copy(bookmarks = state.bookmarks.filterNot { it.segmentId == segment.id })
        }
        val record = Bookmark(
            segmentId = segment.id,
            utteranceId = segment.utteranceId,
            speakerId = segment.speakerId,
            speakerName = segment.speakerName.ifBlank { segment.speakerId },
            text = segment.text,
            translation = segment.translation,
            startMs = segment.startMs,
            createdAtMs = nowMs,
        )
        return state.copy(bookmarks = (state.bookmarks + record).takeLast(BookmarkStore.MAX_BOOKMARKS))
    }

    /** Restores persisted bookmarks after process start (store load is best-effort). */
    fun restoreBookmarks(state: HoloVoiceUiState, bookmarks: List<Bookmark>): HoloVoiceUiState =
        state.copy(bookmarks = bookmarks.distinctBy { it.segmentId }.takeLast(BookmarkStore.MAX_BOOKMARKS))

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
        return renameSpeakerDirect(state, targetId, state.renameDraft)
            .copy(renameSpeakerId = null, renameDraft = "")
    }

    fun renameSpeakerDirect(state: HoloVoiceUiState, speakerId: String, newName: String): HoloVoiceUiState {
        val cleaned = newName.trim()
        if (cleaned.isEmpty()) return state
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.id == speakerId) sp.copy(name = cleaned, enrolled = sp.voiceprintVector.isNotEmpty() || sp.enrolled) else sp
        }
        val updatedSegments = state.segments.map { seg ->
            if (seg.speakerId == speakerId) seg.copy(speakerName = cleaned) else seg
        }
        val updatedPartials = state.activePartialBySpeaker.mapValues { (k, seg) ->
            if (k == speakerId) seg.copy(speakerName = cleaned) else seg
        }
        return state.copy(
            speakers = updatedSpeakers,
            segments = updatedSegments,
            activePartialBySpeaker = updatedPartials,
            statusBanner = RuntimeStrings.rememberedSpeakerBanner(cleaned),
        )
    }

    fun cancelRenameSpeaker(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(renameSpeakerId = null, renameDraft = "")

    // ---- T15 caption editing & speaker management ----

    /**
     * Corrects the text of a finalized transcript segment (edit entry on transcript rows).
     * Blank edits are ignored; the segment is flagged [CaptionSegment.edited] so history/export
     * can keep provenance. Partial rows are not editable here (they are still being recognized).
     */
    fun editSegmentText(state: HoloVoiceUiState, segmentId: String, newText: String): HoloVoiceUiState {
        val cleaned = newText.trim()
        if (cleaned.isEmpty()) return state
        var changed = false
        val updatedSegments = state.segments.map { seg ->
            if (seg.id == segmentId && seg.text != cleaned) {
                changed = true
                seg.copy(text = cleaned, edited = true)
            } else {
                seg
            }
        }
        if (!changed) return state
        return state.copy(segments = updatedSegments)
    }

    /** Sets a user-chosen speaker color (hex `#RRGGBB`); render-time color-blind remap still applies. */
    fun setSpeakerColor(state: HoloVoiceUiState, speakerId: String, colorHex: String): HoloVoiceUiState {
        val cleaned = colorHex.trim()
        if (!cleaned.matches(Regex("^#[0-9A-Fa-f]{6}$"))) return state
        return state.copy(
            speakers = state.speakers.map { sp ->
                if (sp.id == speakerId) sp.copy(colorHex = cleaned.uppercase()) else sp
            },
        )
    }

    /**
     * Merges [sourceId] into [targetId] for manual unknown-speaker clustering: every segment,
     * rolling partial and bookmark record attributed to the source is re-attributed to the target
     * (taking the target's display name), profiles are combined (embedding/enrollment/anchor/
     * activity) and the source profile is removed. This is the A-side merge; daemon/WS
     * propagation uses the existing `speaker.merge` protocol frame via the B-owned client
     * (contract A-T15).
     */
    fun mergeSpeakers(state: HoloVoiceUiState, sourceId: String, targetId: String): HoloVoiceUiState {
        if (sourceId == targetId) return state
        val source = state.speakers.firstOrNull { it.id == sourceId } ?: return state
        val target = state.speakers.firstOrNull { it.id == targetId } ?: return state

        val mergedTarget = target.copy(
            name = target.name.ifBlank { source.name },
            role = if (target.isSelf || source.isSelf) SpeakerRole.SELF else target.role,
            enrolled = target.enrolled || source.enrolled,
            confidence = maxOf(target.confidence, source.confidence),
            voiceprintVector = target.voiceprintVector.takeIf { it.isNotEmpty() } ?: source.voiceprintVector,
            anchor = if (target.anchor.pinned) target.anchor else source.anchor,
            active = target.active || source.active,
            lastSpokeMs = maxOf(target.lastSpokeMs, source.lastSpokeMs),
        )

        val reattribute: (CaptionSegment) -> CaptionSegment = { seg ->
            if (seg.speakerId == sourceId) {
                seg.copy(speakerId = targetId, speakerName = mergedTarget.name, isSelf = mergedTarget.isSelf)
            } else {
                seg
            }
        }
        val updatedSegments = state.segments.map(reattribute)
        val updatedPartials = state.activePartialBySpeaker.mapValues { (id, seg) ->
            if (id == sourceId) reattribute(seg) else seg
        }.let { map ->
            // Fold a source-keyed partial into the target key (target key wins on collision).
            val result = LinkedHashMap<String, CaptionSegment>()
            map.forEach { (id, seg) ->
                val key = if (id == sourceId) targetId else id
                val existing = result[key]
                result[key] = if (existing == null || seg.endMs >= existing.endMs) seg else existing
            }
            result
        }
        val updatedBookmarks = state.bookmarks.map { b ->
            if (b.speakerId == sourceId) {
                b.copy(speakerId = targetId, speakerName = mergedTarget.name)
            } else {
                b
            }
        }
        val updatedSpeakers = state.speakers
            .filterNot { it.id == sourceId }
            .map { if (it.id == targetId) mergedTarget else it }

        return recomputeProjections(
            state.copy(
                speakers = updatedSpeakers,
                segments = updatedSegments,
                activePartialBySpeaker = updatedPartials,
                bookmarks = updatedBookmarks,
                selectedSpeakerFilterId = if (state.selectedSpeakerFilterId == sourceId) {
                    targetId
                } else {
                    state.selectedSpeakerFilterId
                },
                renameSpeakerId = if (state.renameSpeakerId == sourceId) null else state.renameSpeakerId,
                statusBanner = RuntimeStrings.speakersMergedBanner(source.name, mergedTarget.name),
            ),
        )
    }

    fun generateExportPreview(state: HoloVoiceUiState, format: ExportFormat): HoloVoiceUiState {
        val content = TranscriptFormatter.format(
            segments = state.filteredTranscript,
            format = format,
            includeTranslation = state.providerConfig.bilingualEnabled,
            bookmarkedIds = state.bookmarkedSegmentIds,
        )
        return state.copy(
            exportPreviewFormat = format,
            exportPreviewContent = content,
            exportSaveState = ExportSaveState.READY,
        )
    }

    /** Only an explicit user stop retains an unfinished line. A later decoder final replaces it by utterance ID. */
    fun retainStoppedPartials(state: HoloVoiceUiState): HoloVoiceUiState {
        if (state.activePartialBySpeaker.isEmpty()) return state
        val rows = state.segments.associateByTo(linkedMapOf()) { it.utteranceId }
        for (partial in state.activePartialBySpeaker.values) {
            if (partial.text.isBlank() || rows[partial.utteranceId]?.isFinal == true) continue
            rows[partial.utteranceId] = partial.copy(
                text = RuntimeStrings.unconfirmedAtStop(partial.text),
                retainedAtStop = true,
            )
        }
        return state.copy(segments = rows.values.toList().takeLast(maxStoredSegments), activePartialBySpeaker = emptyMap())
    }

    fun closeExportPreview(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(exportPreviewFormat = null, exportPreviewContent = null, exportSaveState = ExportSaveState.READY)

    // ---- Real >=2.5s VAD-Gated CAM++ Voiceprint Enrollment Modal ----

    fun openVoiceprintModal(state: HoloVoiceUiState): HoloVoiceUiState {
        val alreadyEnrolled = state.selfSpeaker.enrolled
        return state.copy(
            voiceprintModal = VoiceprintOnboardingState(
                open = true,
                stage = if (alreadyEnrolled) VoiceprintStage.ENROLLED else VoiceprintStage.IDLE,
                enrolledConfidence = if (alreadyEnrolled) state.selfSpeaker.confidence else 0f,
                embeddingDim = state.selfSpeaker.voiceprintVector.size.takeIf { it > 0 } ?: SpeakerClusteringEngine.EMBEDDING_DIM,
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
                voicedDurationMs = 0L,
                vadActive = false,
                waveformSamples = emptyList(),
                errorMessage = null,
            ),
        )

    fun updateVoiceprintProgress(
        state: HoloVoiceUiState,
        voicedDurationMs: Long,
        rms: Float,
        vadActive: Boolean = true,
    ): HoloVoiceUiState {
        val current = state.voiceprintModal
        if (current.stage != VoiceprintStage.RECORDING) return state
        val samples = (current.waveformSamples + rms.coerceIn(0f, 1f)).takeLast(24)
        return state.copy(
            voiceprintModal = current.copy(
                elapsedMs = voicedDurationMs.coerceAtMost(current.targetVoicedDurationMs),
                voicedDurationMs = voicedDurationMs.coerceAtMost(current.targetVoicedDurationMs),
                vadActive = vadActive,
                currentRms = rms.coerceIn(0f, 1f),
                waveformSamples = samples,
            ),
        )
    }

    fun failVoiceprintEnrollment(state: HoloVoiceUiState, message: String): HoloVoiceUiState =
        state.copy(
            voiceprintModal = state.voiceprintModal.copy(
                stage = VoiceprintStage.IDLE,
                vadActive = false,
                currentRms = 0f,
                waveformSamples = emptyList(),
                errorMessage = message,
            ),
            statusBanner = message,
        )

    fun completeVoiceprintEnrollment(
        state: HoloVoiceUiState,
        embedding: List<Float>,
        confidence: Float = 0.95f,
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
                elapsedMs = state.voiceprintModal.targetVoicedDurationMs,
                voicedDurationMs = state.voiceprintModal.targetVoicedDurationMs,
                vadActive = false,
                enrolledConfidence = confidence.coerceIn(0.75f, 0.99f),
                embeddingDim = embedding.size,
                errorMessage = null,
            ),
            statusBanner = RuntimeStrings.voiceEnrolledBanner(embedding.size, (confidence * 100).toInt()),
        )
    }

    fun resetVoiceprint(state: HoloVoiceUiState): HoloVoiceUiState {
        val updatedSpeakers = state.speakers.map { sp ->
            if (sp.isSelf) sp.copy(enrolled = false, voiceprintVector = emptyList()) else sp
        }
        return state.copy(
            speakers = updatedSpeakers,
            voiceprintModal = VoiceprintOnboardingState(open = true, stage = VoiceprintStage.IDLE),
            statusBanner = RuntimeStrings.voiceClearedBanner(),
        )
    }

    fun closeVoiceprintModal(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(voiceprintModal = state.voiceprintModal.copy(open = false))

    // ---- Provider, Compute Tier & Translation Settings Modal ----

    fun openProviderModal(state: HoloVoiceUiState): HoloVoiceUiState {
        val cfg = state.providerConfig
        return state.copy(
            providerModal = ProviderModalState(
                open = true,
                draftDaemonUrl = cfg.daemonUrl,
                draftProvider = cfg.provider,
                draftAudioSourceMode = cfg.audioSourceMode,
                draftAutoRouteComputeTier = cfg.autoRouteComputeTier,
                draftTargetLang = cfg.targetLang,
                draftBilingual = cfg.bilingualEnabled,
                draftStereoSplit = cfg.dualChannelStereoSplit,
                draftPairingToken = cfg.pairingToken,
                draftPairingCode = "",
                draftPhoneCompanionUrl = cfg.phoneCompanionUrl,
                draftTranslationBackend = cfg.translationBackend,
                draftTranslationEndpoint = cfg.translationEndpoint,
                draftTranslationModel = cfg.translationModel,
                draftTranslationApiKey = cfg.translationApiKey,
                draftCloudApiKey = cfg.cloudApiKey,
                draftCloudAppKey = cfg.cloudAppKey,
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
        val needsDaemonUrl = draft.draftProvider == ProviderKind.MAC_LAN_DAEMON ||
            (draft.draftProvider.tier == ComputeTier.CLOUD_REALTIME && draft.draftCloudApiKey.isBlank())

        if (needsDaemonUrl &&
            !(cleanedUrl.startsWith("http://") || cleanedUrl.startsWith("https://") || cleanedUrl.startsWith("ws://") || cleanedUrl.startsWith("wss://"))
        ) {
            return state.copy(
                providerModal = draft.copy(validationError = RuntimeStrings.invalidDaemonUrlError()),
            )
        }

        val nextConfig = state.providerConfig.copy(
            daemonUrl = cleanedUrl.ifEmpty { "http://127.0.0.1:9488" },
            provider = draft.draftProvider,
            audioSourceMode = draft.draftAudioSourceMode,
            autoRouteComputeTier = draft.draftAutoRouteComputeTier,
            targetLang = draft.draftTargetLang,
            bilingualEnabled = draft.draftBilingual,
            dualChannelStereoSplit = draft.draftStereoSplit,
            pairingToken = draft.draftPairingToken.trim(),
            phoneCompanionUrl = draft.draftPhoneCompanionUrl.trim(),
            translationBackend = draft.draftTranslationBackend,
            translationEndpoint = draft.draftTranslationEndpoint.trim(),
            translationModel = draft.draftTranslationModel.trim(),
            translationApiKey = draft.draftTranslationApiKey.trim(),
            cloudApiKey = draft.draftCloudApiKey.trim(),
            cloudAppKey = draft.draftCloudAppKey.trim(),
        )
        val nextStatus = when (draft.draftProvider) {
            ProviderKind.ON_DEVICE_SHERPA -> when {
                state.providerReadiness.onDevice -> ConnectionStatus.ON_DEVICE_READY
                !state.modelStatus.ready -> ConnectionStatus.ON_DEVICE_MODELS_MISSING
                else -> ConnectionStatus.IDLE
            }
            else -> ConnectionStatus.CONNECTING
        }
        return state.copy(
            providerConfig = nextConfig,
            activeComputeTier = draft.draftProvider.tier,
            audioSourceMode = draft.draftAudioSourceMode,
            connectionStatus = nextStatus,
            providerModal = draft.copy(open = false, validationError = null),
            statusBanner = RuntimeStrings.computeTierSwitchedBanner(draft.draftProvider.tier, draft.draftProvider.displayName),
        )
    }

    fun closeProviderModal(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(providerModal = state.providerModal.copy(open = false, validationError = null))

    fun dismissBanner(state: HoloVoiceUiState): HoloVoiceUiState =
        state.copy(statusBanner = null)

    fun recomputeProjections(state: HoloVoiceUiState): HoloVoiceUiState {
        val projected = state.speakers.associate { sp ->
            sp.id to anchorEngine.projectSpeaker(sp, state.viewerYawDeg, state.viewerPitchDeg)
        }
        return state.copy(projections = projected)
    }

    private fun mergeSpeakersPreservingLocalVectors(
        existing: List<SpeakerProfile>,
        incoming: List<SpeakerProfile>,
    ): List<SpeakerProfile> {
        if (incoming.isEmpty()) return existing
        val existingById = existing.associateBy { it.id }
        val merged = incoming.map { sp ->
            val local = existingById[sp.id]
            when {
                // Preserve the local CAM++ centroid and the user-customized/render color across
                // daemon snapshots; the server owns names/roles but the headset owns presentation.
                local != null && (sp.voiceprintVector.isEmpty() || local.colorHex != sp.colorHex) -> sp.copy(
                    voiceprintVector = if (sp.voiceprintVector.isNotEmpty()) sp.voiceprintVector else local.voiceprintVector,
                    enrolled = sp.enrolled || local.enrolled,
                    colorHex = local.colorHex,
                )
                local != null && sp.voiceprintVector.isEmpty() && local.voiceprintVector.isNotEmpty() ->
                    sp.copy(voiceprintVector = local.voiceprintVector, enrolled = sp.enrolled || local.enrolled)
                else -> sp
            }
        }
        return if (merged.any { it.isSelf }) merged else listOf(existing.firstOrNull { it.isSelf } ?: SpeakerClusteringEngine.defaultSelfSpeaker()) + merged
    }

    private fun seatAzimuthForIndex(interlocutorIndex: Int): Float = when (interlocutorIndex % 5) {
        0 -> 0f
        1 -> -30f
        2 -> 30f
        3 -> -52f
        else -> 52f
    }
}
