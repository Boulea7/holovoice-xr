package dev.holovoice.xr.state

import android.content.Context
import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.demo.HoloVoiceDemoSimulator
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.QuickReplyChoice
import dev.holovoice.xr.network.HoloVoiceConfigStore
import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.spatial.PicoWorldAnchorBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Shared stateful controller bridging PICO OS 6 Spatial Compose UI containers with
 * `CaptionStateMachine`, `PcmAudioStreamer`, `HoloVoiceDaemonClient`, and `HoloVoiceDemoSimulator`.
 */
class HoloVoiceController(
    private val machine: CaptionStateMachine = CaptionStateMachine(),
    private val demoSimulator: HoloVoiceDemoSimulator = HoloVoiceDemoSimulator(),
    private val audioStreamer: PcmAudioStreamer = PcmAudioStreamer(),
    private val daemonClient: HoloVoiceDaemonClient = HoloVoiceDaemonClient(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(seedInitialState())
    val state: StateFlow<HoloVoiceUiState> = _state.asStateFlow()

    private var appContext: Context? = null
    private var initialized = false
    private var enrollmentJob: Job? = null
    private val enrollmentSamples = ArrayList<Short>(48_000)

    private fun seedInitialState(): HoloVoiceUiState {
        var s = machine.initialState()
        demoSimulator.seedInitialSegments().forEach { seg ->
            s = machine.ingestCaption(s, seg)
        }
        return s
    }

    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        val saved = HoloVoiceConfigStore.load(context.applicationContext)
        _state.update { it.copy(providerConfig = saved) }
        restartSession(saved)
    }

    fun restartSession(config: ProviderConfig = _state.value.providerConfig) {
        demoSimulator.stop()
        daemonClient.disconnectWebSocket()
        audioStreamer.stop()

        if (config.provider == ProviderKind.DEMO) {
            _state.update { it.copy(connectionStatus = ConnectionStatus.DEMO_LOCAL) }
            demoSimulator.start(scope) { segment ->
                _state.update { cur -> machine.ingestCaption(cur, segment) }
            }
            if (_state.value.micStreaming) {
                startAudioStream(preferLoopback = true, stereoSplit = config.dualChannelStereoSplit)
            }
            return
        }

        _state.update { it.copy(connectionStatus = ConnectionStatus.CONNECTING) }
        scope.launch {
            val health = daemonClient.fetchHealth(config)
            if (health != null) {
                _state.update {
                    it.copy(
                        providerReadiness = health.readiness,
                        statusBanner = "Connected to holovoice-daemon v${health.version} (${config.provider.displayName})",
                    )
                }
                daemonClient.patchConfig(config)
            }
        }

        daemonClient.connectWebSocket(
            config = config,
            onConnected = {
                _state.update { it.copy(connectionStatus = ConnectionStatus.CONNECTED) }
                if (_state.value.micStreaming) {
                    startAudioStream(preferLoopback = false, stereoSplit = config.dualChannelStereoSplit)
                }
            },
            onEvent = { event ->
                _state.update { cur -> machine.applyServerEvent(cur, event) }
            },
            onDisconnected = { reason ->
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.RECONNECTING,
                        statusBanner = "Daemon unreachable (${reason ?: "offline"}) — running Demo Simulator fallback",
                    )
                }
                demoSimulator.start(scope) { segment ->
                    _state.update { cur -> machine.ingestCaption(cur, segment) }
                }
            },
        )
    }

    private fun startAudioStream(preferLoopback: Boolean, stereoSplit: Boolean) {
        audioStreamer.start(
            scope = scope,
            context = appContext,
            preferLoopback = preferLoopback,
            stereoSplit = stereoSplit,
        ) { chunk ->
            _state.update { cur -> machine.updateMicRms(cur, chunk.rms) }
            synchronized(enrollmentSamples) {
                if (_state.value.voiceprintModal.stage == dev.holovoice.xr.model.VoiceprintStage.RECORDING) {
                    for (s in chunk.samples) {
                        if (enrollmentSamples.size < 48_000) enrollmentSamples.add(s)
                    }
                }
            }
            if (_state.value.providerConfig.provider != ProviderKind.DEMO && _state.value.connectionStatus == ConnectionStatus.CONNECTED) {
                daemonClient.sendPcmBinary(chunk.pcm16Bytes)
            }
        }
    }

    // ---- Mode & Spatial Controls ----

    fun switchMode(mode: DisplayMode) {
        _state.update { machine.switchMode(it, mode) }
    }

    fun toggleBilingual() {
        _state.update { machine.toggleBilingual(it) }
        val cfg = _state.value.providerConfig
        appContext?.let { HoloVoiceConfigStore.save(it, cfg) }
        daemonClient.sendProviderSelect(cfg.provider, cfg.targetLang, cfg.bilingualEnabled)
    }

    fun toggleMicStreaming() {
        _state.update { machine.toggleMicStreaming(it) }
        val s = _state.value
        if (s.micStreaming) {
            startAudioStream(
                preferLoopback = s.providerConfig.provider == ProviderKind.DEMO,
                stereoSplit = s.providerConfig.dualChannelStereoSplit,
            )
        } else {
            audioStreamer.stop()
            _state.update { machine.updateMicRms(it, 0f) }
        }
    }

    fun panViewerYaw(deltaDeg: Float) {
        _state.update { machine.setViewerYaw(it, it.viewerYawDeg + deltaDeg) }
    }

    fun resetViewerYaw() {
        _state.update { machine.setViewerYaw(it, 0f) }
    }

    fun focusSpeaker(speakerId: String) {
        _state.update { machine.focusSpeakerInFov(it, speakerId) }
    }

    fun toggleFaceBoxAssist() {
        _state.update { machine.toggleFaceBoxAssist(it) }
    }

    fun onCameraFaceDetected(speakerId: String, box: NormalizedFaceBox) {
        _state.update { machine.applyFaceBoxToSpeaker(it, speakerId, box) }
    }

    fun togglePinSpeaker(speakerId: String) {
        val current = _state.value.speakers.firstOrNull { it.id == speakerId } ?: return
        if (current.anchor.pinned) {
            _state.update { machine.unpinSpeaker(it, speakerId) }
            val updated = _state.value.speakers.firstOrNull { it.id == speakerId }?.anchor ?: return
            daemonClient.sendSpeakerAnchor(speakerId, updated)
            return
        }
        _state.update { machine.pinSpeakerAtCurrentGaze(it, speakerId) }
        val pinnedAnchor = _state.value.speakers.firstOrNull { it.id == speakerId }?.anchor ?: return
        daemonClient.sendSpeakerAnchor(speakerId, pinnedAnchor)
        scope.launch {
            val worldUuid = PicoWorldAnchorBridge.tryCreateWorldAnchor(speakerId, pinnedAnchor)
            if (worldUuid != null) {
                _state.update { cur ->
                    machine.pinSpeakerAtCurrentGaze(
                        state = cur,
                        speakerId = speakerId,
                        distanceM = pinnedAnchor.distanceM,
                        worldAnchorUuid = worldUuid,
                    )
                }
            }
            if (_state.value.providerConfig.provider != ProviderKind.DEMO) {
                daemonClient.postSpeakerAnchor(_state.value.providerConfig, speakerId, pinnedAnchor)
            }
        }
    }

    // ---- Galgame Mode ----

    fun toggleGalgameBacklog() {
        _state.update { machine.toggleGalgameBacklog(it) }
    }

    fun selectQuickReply(choice: QuickReplyChoice) {
        val nextStart = (_state.value.segments.lastOrNull()?.endMs ?: 20_000L) + 800L
        _state.update { machine.selectQuickReply(it, choice, nextStart) }
    }

    // ---- Feishu Calm Mode ----

    fun toggleTranscriptDrawer() {
        _state.update { machine.toggleTranscriptDrawer(it) }
    }

    fun updateSearchQuery(query: String) {
        _state.update { machine.updateSearchQuery(it, query) }
    }

    fun selectSpeakerFilter(speakerId: String?) {
        _state.update { machine.selectSpeakerFilter(it, speakerId) }
    }

    fun toggleSelfOnlyFilter() {
        _state.update { machine.toggleSelfOnlyFilter(it) }
    }

    fun openRenameSpeaker(speakerId: String) {
        _state.update { machine.openRenameSpeaker(it, speakerId) }
    }

    fun updateRenameDraft(draft: String) {
        _state.update { machine.updateRenameDraft(it, draft) }
    }

    fun commitRenameSpeaker() {
        val targetId = _state.value.renameSpeakerId
        val newName = _state.value.renameDraft.trim()
        _state.update { machine.commitRenameSpeaker(it) }
        if (targetId != null && newName.isNotEmpty()) {
            daemonClient.sendSpeakerRename(targetId, newName)
            if (_state.value.providerConfig.provider != ProviderKind.DEMO) {
                scope.launch {
                    daemonClient.patchSpeakerName(_state.value.providerConfig, targetId, newName)
                }
            }
        }
    }

    fun cancelRenameSpeaker() {
        _state.update { machine.cancelRenameSpeaker(it) }
    }

    fun exportTranscript(format: ExportFormat) {
        _state.update { machine.generateExportPreview(it, format) }
        val ctx = appContext ?: return
        val content = _state.value.exportPreviewContent ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val outDir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "exports").apply { mkdirs() }
                val file = File(outDir, "holovoice-transcript.${format.extension}")
                file.writeText(content)
                _state.update { it.copy(statusBanner = "Saved ${format.label} export (${file.name})") }
            }
        }
    }

    fun closeExportPreview() {
        _state.update { machine.closeExportPreview(it) }
    }

    // ---- 3-Second Register My Voice Onboarding (CE-011) ----

    fun openVoiceprintModal() {
        _state.update { machine.openVoiceprintModal(it) }
    }

    fun startVoiceprintEnrollment() {
        enrollmentJob?.cancel()
        synchronized(enrollmentSamples) { enrollmentSamples.clear() }
        _state.update { machine.startVoiceprintRecording(it) }

        enrollmentJob = scope.launch {
            val totalMs = 3000L
            val stepMs = 120L
            var elapsed = 0L
            var sampleCursor = 0L
            while (elapsed < totalMs) {
                delay(stepMs)
                elapsed += stepMs
                val liveRms = _state.value.micRmsLevel
                val syntheticFrame = PcmAudioStreamer.synthesizeVocalFrame(1920, sampleCursor)
                sampleCursor += 1920
                val rms = if (liveRms > 0.04f) liveRms else PcmAudioStreamer.computeRms(syntheticFrame, false).first
                synchronized(enrollmentSamples) {
                    if (enrollmentSamples.size < 48_000) {
                        for (s in syntheticFrame) {
                            if (enrollmentSamples.size < 48_000) enrollmentSamples.add(s)
                        }
                    }
                }
                _state.update { machine.updateVoiceprintProgress(it, elapsed, rms) }
            }

            val captured: ShortArray = synchronized(enrollmentSamples) { enrollmentSamples.toShortArray() }
            val embedding = machine.clusteringEngine.extractVoiceprintEmbedding(captured, 16000)
            _state.update { machine.completeVoiceprintEnrollment(it, embedding, confidence = 0.97f) }

            val cfg = _state.value.providerConfig
            if (cfg.provider != ProviderKind.DEMO) {
                daemonClient.enrollVoiceprint(
                    config = cfg,
                    speakerId = SpeakerClusteringEngine.SELF_SPEAKER_ID,
                    name = _state.value.selfSpeaker.name,
                    durationMs = totalMs,
                    pcmBytes = PcmAudioStreamer.shortsToLittleEndianBytes(captured),
                )
            }
        }
    }

    fun resetVoiceprint() {
        enrollmentJob?.cancel()
        _state.update { machine.resetVoiceprint(it) }
    }

    fun closeVoiceprintModal() {
        enrollmentJob?.cancel()
        _state.update { machine.closeVoiceprintModal(it) }
    }

    // ---- Provider & Audio Settings Modal (CE-011) ----

    fun openProviderModal() {
        _state.update { machine.openProviderModal(it) }
    }

    fun updateProviderDraft(transform: (ProviderModalState) -> ProviderModalState) {
        _state.update { machine.updateProviderModal(it, transform) }
    }

    fun applyProviderModal() {
        val before = _state.value.providerConfig
        _state.update { machine.applyProviderModal(it) }
        val after = _state.value.providerConfig
        if (_state.value.providerModal.validationError == null) {
            appContext?.let { HoloVoiceConfigStore.save(it, after) }
            if (before != after) {
                restartSession(after)
            }
        }
    }

    fun closeProviderModal() {
        _state.update { machine.closeProviderModal(it) }
    }

    fun dismissBanner() {
        _state.update { machine.dismissBanner(it) }
    }

    fun exportTextSnapshot(format: ExportFormat): String =
        TranscriptFormatter.format(
            segments = _state.value.filteredTranscript,
            format = format,
            includeTranslation = _state.value.providerConfig.bilingualEnabled,
        )

    companion object {
        val shared: HoloVoiceController by lazy { HoloVoiceController() }
    }
}
