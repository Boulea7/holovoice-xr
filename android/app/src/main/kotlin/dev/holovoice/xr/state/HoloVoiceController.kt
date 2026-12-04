package dev.holovoice.xr.state

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.holovoice.xr.asr.AsrLanguage
import dev.holovoice.xr.asr.AsrRecognitionSettings
import dev.holovoice.xr.asr.OnDeviceSpeechEngine
import dev.holovoice.xr.audio.AudioFocusGate
import dev.holovoice.xr.audio.HeadsetMicrophone
import dev.holovoice.xr.audio.HoloVoiceAudioService
import dev.holovoice.xr.audio.MicCoexistenceEvent
import dev.holovoice.xr.audio.MicCoexistenceMachine
import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.audio.PcmReplayRingBuffer
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.diarize.VoiceprintStore
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.export.TranscriptDocument
import dev.holovoice.xr.export.ExportDraftCache
import dev.holovoice.xr.export.ExportSaveState
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DiscoveredDaemon
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.VadTelemetry
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.models.OfflineModelRegistry
import dev.holovoice.xr.network.DirectCloudAsrClient
import dev.holovoice.xr.network.HoloVoiceConfigStore
import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.network.MdnsDaemonDiscovery
import dev.holovoice.xr.network.PhoneCompanionReceiver
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import dev.holovoice.xr.spatial.PicoWorldAnchorBridge
import dev.holovoice.xr.translate.ClausePrefixTranslator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dev.holovoice.xr.platform.LaunchActivity
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Shared stateful production controller for HoloVoice XR on PICO Space Pro (Android 16 ARM64):
 * - Tier 1: 100% Offline On-Device (`OnDeviceSpeechEngine` via `sherpa-onnx` v2.0.3 static AAR)
 * - Tier 2: Mac / PC LAN Offload (`holovoice-daemon` `:9488` + mDNS `_holovoice._tcp` + `?channels=2` + 1s PCM replay ring)
 * - Tier 3: Phone Companion Interlocutor Mic (daemon `/ws/companion` + standalone Space Pro `:9490` WS server)
 * - Tier 4: Cloud Realtime (OpenAI Realtime GA / Doubao SAUC v3 / Deepgram Nova-3 via daemon or direct key)
 * - Decoupled GMS-free Clause-Prefix Real-Time Translator (`ClausePrefixTranslator`) across EVERY tier!
 *
 * ZERO demo simulators, ZERO sine-wave fallbacks, ZERO Alice/Kenji/Mina defaults.
 */
class HoloVoiceController(
    private val machine: CaptionStateMachine = CaptionStateMachine(),
    private val audioStreamer: PcmAudioStreamer = PcmAudioStreamer(),
    private val onDeviceEngine: OnDeviceSpeechEngine = OnDeviceSpeechEngine(),
    private val daemonClient: HoloVoiceDaemonClient = HoloVoiceDaemonClient(),
    private val directCloudClient: DirectCloudAsrClient = DirectCloudAsrClient(),
    private val phoneCompanionReceiver: PhoneCompanionReceiver = PhoneCompanionReceiver(),
    private val translator: ClausePrefixTranslator = ClausePrefixTranslator(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val translationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(machine.initialState())
    val state: StateFlow<HoloVoiceUiState> = _state.asStateFlow()

    private val _vadTelemetry = MutableSharedFlow<VadTelemetry>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val vadTelemetry: SharedFlow<VadTelemetry> = _vadTelemetry.asSharedFlow()

    private val pcmReplayRing = PcmReplayRingBuffer(maxBytes = 32_000)

    private var appContext: Context? = null
    private var exportDraft: TranscriptDocument? = null
    @Volatile private var stopDrain: CompletableDeferred<Unit>? = null
    private var voiceprintStore: VoiceprintStore? = null
    private var onboardingStore: OnboardingGuideStore? = null
    private var appearanceStore: CaptionAppearanceStore? = null
    private var bookmarkStore: BookmarkStore? = null
    private var recognitionStore: RecognitionPreferencesStore? = null
    private var historyStore: TranscriptHistoryStore? = null
    private val onboardingMachine = OnboardingGuideMachine()
    private var mdnsDiscovery: MdnsDaemonDiscovery? = null
    private var initialized = false
    private enum class MicrophoneAction { CAPTIONS, ENROLLMENT }
    private var pendingMicAction: MicrophoneAction? = null
    private val headsetMicrophone = HeadsetMicrophone()
    // T14 mic occupancy/focus/preemption state machine + Android audio-focus gate.
    private val micCoexistence = MicCoexistenceMachine()
    private val audioFocusGate = AudioFocusGate()
    @Volatile private var enrollmentGeneration = 0L
    @Volatile private var daemonConnected = false
    @Volatile private var sessionGeneration = 0L

    // Tracks daemon-backed enrollment capture when on-device CAM++ isn't present
    private val daemonEnrollShorts = ArrayList<Short>(48_000)
    @Volatile
    private var daemonEnrollingActive = false
    @Volatile
    private var phoneCompanionLastSpeakerName: String? = null

    init {
        onDeviceEngine.setListener(
            object : OnDeviceSpeechEngine.Listener {
                override fun onVadSignal(signal: OnDeviceSpeechEngine.VadFrameSignal) {
                    if (!_state.value.sessionRequested) return
                    val activeSpk = _state.value.latestSpeakerId
                    _state.update {
                        machine.updateVadTelemetry(it, signal.speechActive, signal.energy, signal.timestampMs)
                    }
                    _vadTelemetry.tryEmit(
                        VadTelemetry(
                            active = signal.speechActive,
                            energy = signal.energy,
                            timestampMs = signal.timestampMs,
                            activeSpeakerId = activeSpk,
                        ),
                    )
                }

                override fun onPartial(partial: OnDeviceSpeechEngine.PartialRecognition) {
                    val cur = _state.value
                    val isPhoneCompanionAudio = cur.activeComputeTier == ComputeTier.PHONE_COMPANION
                    val speakerId = when {
                        isPhoneCompanionAudio -> cur.activeInterlocutors.lastOrNull()?.id ?: "speaker-1"
                        cur.latestSpeakerId != null -> cur.latestSpeakerId
                        else -> "speaker-1"
                    }
                    val speaker = cur.speakers.firstOrNull { it.id == speakerId }
                    val speakerName = speaker?.name
                        ?: phoneCompanionLastSpeakerName
                        ?: if (speakerId == SpeakerClusteringEngine.SELF_SPEAKER_ID) "Me" else "Speaker 1"

                    val seg = CaptionSegment(
                        id = "${partial.utteranceId}-p",
                        utteranceId = partial.utteranceId,
                        speakerId = speakerId,
                        speakerName = speakerName,
                        isSelf = speaker?.isSelf ?: (speakerId == SpeakerClusteringEngine.SELF_SPEAKER_ID),
                        text = partial.text,
                        lang = partial.lang,
                        targetLang = cur.providerConfig.targetLang,
                        isFinal = false,
                        confidence = 0.88f,
                        startMs = partial.startMs,
                        endMs = partial.timestampMs,
                        computeTier = if (isPhoneCompanionAudio) ComputeTier.PHONE_COMPANION else ComputeTier.ON_DEVICE_OFFLINE,
                        sourceRole = if (isPhoneCompanionAudio) "interlocutor_mic" else "wearer_mic",
                    )
                    _state.update {
                        val next = machine.ingestCaption(it, seg)
                        if (!it.sessionRequested && stopDrain != null) machine.retainStoppedPartials(next) else next
                    }
                    scheduleTranslationIfNeeded(seg)
                }

                override fun onFinal(final: OnDeviceSpeechEngine.FinalRecognition) {
                    val cur = _state.value
                    val isPhoneCompanionAudio = cur.activeComputeTier == ComputeTier.PHONE_COMPANION
                    val classification = machine.clusteringEngine.classifyEmbedding(
                        embedding = final.speakerEmbedding,
                        nearFieldRms = if (isPhoneCompanionAudio) 0.02f else final.rms,
                        speakers = cur.speakers,
                        timestampMs = final.endMs,
                        speechDurationMs = final.speechDurationMs,
                    )
                    val resolvedName = if (isPhoneCompanionAudio && classification.createdNewSpeaker && !phoneCompanionLastSpeakerName.isNullOrBlank()) {
                        phoneCompanionLastSpeakerName!!
                    } else {
                        classification.speakerName
                    }

                    // Persist updated 192-dim CAM++ centroid when >= 1.0s clean speech gate passes
                    val updatedCentroid = classification.updatedCentroid
                    if (updatedCentroid != null && updatedCentroid.isNotEmpty()) {
                        _state.update {
                            machine.updateSpeakerCentroid(
                                state = it,
                                speakerId = classification.speakerId,
                                speakerName = resolvedName,
                                centroid = updatedCentroid,
                                isSelf = classification.isSelf,
                            )
                        }
                        persistSpeakersAsync()
                    }

                    val seg = CaptionSegment(
                        id = final.utteranceId,
                        utteranceId = final.utteranceId,
                        speakerId = classification.speakerId,
                        speakerName = resolvedName,
                        isSelf = classification.isSelf,
                        text = final.text,
                        lang = final.lang,
                        targetLang = cur.providerConfig.targetLang,
                        isFinal = true,
                        confidence = (final.confidence * 0.6f + classification.confidence * 0.4f).coerceIn(0.55f, 0.99f),
                        emotion = final.emotion,
                        events = final.events,
                        startMs = final.startMs,
                        endMs = final.endMs,
                        computeTier = if (isPhoneCompanionAudio) ComputeTier.PHONE_COMPANION else ComputeTier.ON_DEVICE_OFFLINE,
                        sourceRole = if (isPhoneCompanionAudio) "interlocutor_mic" else "wearer_mic",
                    )
                    _state.update { machine.ingestCaption(it, seg) }
                    persistHistoryAsync()
                    scheduleTranslationIfNeeded(seg)
                }

                override fun onError(message: String) {
                    _state.update { it.copy(statusBanner = message) }
                }
            },
        )
    }

    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
        appContext = appCtx

        val store = VoiceprintStore(appCtx)
        voiceprintStore = store
        val guideStore = OnboardingGuideStore(appCtx)
        onboardingStore = guideStore
        val appearanceStore = CaptionAppearanceStore(appCtx)
        this.appearanceStore = appearanceStore
        val bookmarkStore = BookmarkStore(appCtx)
        this.bookmarkStore = bookmarkStore
        val recognitionStore = RecognitionPreferencesStore(appCtx)
        this.recognitionStore = recognitionStore
        val historyStore = TranscriptHistoryStore(appCtx)
        this.historyStore = historyStore
        val savedSpeakers = store.loadSpeakers()
        val savedConfig = HoloVoiceConfigStore.load(appCtx)
        val savedRecognition = recognitionStore.load()
        // T17: restore durable transcript history under the idempotent hist: namespace so the
        // engine's per-process utterance counter cannot overwrite restored rows.
        val restoredHistory = TranscriptHistoryNamespace.restore(historyStore.load())
        val savedBookmarks = bookmarkStore.load().map { bookmark ->
            bookmark.copy(
                segmentId = TranscriptHistoryNamespace.rewriteId(bookmark.segmentId),
                utteranceId = TranscriptHistoryNamespace.rewriteId(bookmark.utteranceId),
            )
        }

        val micGranted = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val cameraGranted = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

        _state.value = machine.initialState(savedSpeakers).copy(
            providerConfig = savedConfig,
            activeComputeTier = savedConfig.provider.tier,
            audioSourceMode = savedConfig.audioSourceMode,
            micPermissionGranted = micGranted,
            cameraPermissionGranted = cameraGranted,
            phoneCompanionEndpoint = phoneCompanionReceiver.endpointUrl,
            onboarding = onboardingMachine.forFirstLaunch(
                completedBefore = guideStore.isCompleted(),
                micGranted = micGranted,
                cameraGranted = cameraGranted,
            ),
            appearance = appearanceStore.load(),
            bookmarks = savedBookmarks,
            recognition = savedRecognition,
            segments = restoredHistory,
        )

        refreshOnDeviceModels()
        startMdnsDiscovery()
        refreshTranslatorStatus()
    }

    fun onPermissionsUpdated(micGranted: Boolean, cameraGranted: Boolean) {
        val wasMicGranted = _state.value.micPermissionGranted
        _state.update { machine.updatePermissions(it, micGranted, cameraGranted) }
        // T09: keep the three-step guide and its denied-recovery state in sync with live permissions.
        _state.update {
            it.copy(onboarding = onboardingMachine.onPermissions(it.onboarding, micGranted, cameraGranted))
        }
        if (!micGranted && wasMicGranted) {
            if (_state.value.voiceprintModal.stage == VoiceprintStage.RECORDING) {
                failEnrollment(RuntimeStrings.enrollNeedsMicPermission())
            }
            if (_state.value.activeComputeTier != ComputeTier.PHONE_COMPANION) stopSession(userRequested = false)
        } else if (micGranted && !wasMicGranted && pendingMicAction != null) {
            onMicrophonePermissionResult(true)
        }
    }

    // ---- T09 first-launch three-step guide ----

    fun skipOnboardingCamera() {
        _state.update { it.copy(onboarding = onboardingMachine.skipCamera(it.onboarding)) }
    }

    fun advanceOnboarding() {
        _state.update { it.copy(onboarding = onboardingMachine.next(it.onboarding)) }
    }

    /**
     * Completes the guide and persists the choice. When [startCaptionsAfter] is true (the final
     * Start CTA) the caption session begins immediately; otherwise the user lands on the welcome
     * surface, which keeps the prominent microphone recovery card while permission is missing.
     */
    fun finishOnboarding(startCaptionsAfter: Boolean) {
        onboardingStore?.markCompleted()
        _state.update { it.copy(onboarding = onboardingMachine.finish(it.onboarding)) }
        if (startCaptionsAfter) {
            startCaptions(LaunchActivity::requestMicrophonePermission)
        }
    }

    // ---- T11 caption appearance & accessibility ----

    /** Updates one or more appearance fields, clamps at the model boundary and persists. */
    fun updateAppearance(transform: (dev.holovoice.xr.ui.CaptionAppearanceSettings) -> dev.holovoice.xr.ui.CaptionAppearanceSettings) {
        val next = transform(_state.value.appearance).clamped()
        _state.update { it.copy(appearance = next) }
        appearanceStore?.save(next)
    }

    // ---- T17 recognition language, hotword vocabulary and transcript history ----

    /** Sets the explicit on-device recognition language (AsrLanguage wire id; `auto` restores LangID). */
    fun setRecognitionLanguage(wire: String) {
        val normalized = AsrLanguage.fromWire(wire).wireId
        val next = _state.value.recognition.copy(languageWire = normalized)
        _state.update { it.copy(recognition = next) }
        recognitionStore?.save(next)
        applyRecognitionSettings(next)
    }

    /** Saves the hotword/terminology list; terms are trimmed, de-duplicated and bounded by C's normalizer. */
    fun saveHotwords(terms: List<String>) {
        val normalized = AsrRecognitionSettings(hotwords = terms).normalizedHotwords()
        val next = _state.value.recognition.copy(hotwords = normalized)
        _state.update { it.copy(recognition = next) }
        recognitionStore?.save(next)
        applyRecognitionSettings(next)
    }

    private fun recognitionSettings(prefs: RecognitionPreferences): AsrRecognitionSettings =
        AsrRecognitionSettings(
            language = AsrLanguage.fromWire(prefs.languageWire),
            hotwords = prefs.hotwords,
        )

    /** Pushes language/hotword changes to the T24 engine (rebuilds recognizers on its JNI worker). */
    private fun applyRecognitionSettings(prefs: RecognitionPreferences) {
        val ctx = appContext ?: return
        val file = File(ctx.filesDir, RecognitionPreferencesStore.HOTWORDS_FILE_NAME)
        onDeviceEngine.configureHotwordsFile(file)
        onDeviceEngine.updateRecognitionSettings(recognitionSettings(prefs))
    }

    /** Persists the current finalized transcript asynchronously (atomic JSON file write). */
    private fun persistHistoryAsync() {
        val snapshot = _state.value.segments
        scope.launch(Dispatchers.IO) { historyStore?.save(snapshot) }
    }

    fun onMicrophonePermissionResult(granted: Boolean) {
        val action = pendingMicAction ?: return
        pendingMicAction = null
        when (action) {
            MicrophoneAction.CAPTIONS -> if (granted) startCaptions()
            MicrophoneAction.ENROLLMENT -> if (_state.value.voiceprintModal.open) {
                if (granted) startVoiceprintEnrollment() else failEnrollment(RuntimeStrings.enrollNeedsMicPermission())
            }
        }
    }

    fun startCaptions(requestPermission: (() -> Boolean)? = null) {
        val cur = _state.value
        if (!cur.micPermissionGranted && cur.providerConfig.provider != ProviderKind.PHONE_COMPANION) {
            pendingMicAction = MicrophoneAction.CAPTIONS
            if (requestPermission?.invoke() != true) pendingMicAction = null
            return
        }
        _state.update { it.copy(sessionRequested = true, statusBanner = null) }
        restartSession()
    }

    fun refreshOnDeviceModels() {
        val ctx = appContext ?: return
        if (_state.value.loadingModels) return
        val pack = OfflineModelRegistry.resolve(ctx)
        _state.update { cur ->
            val offline = cur.activeComputeTier == ComputeTier.ON_DEVICE_OFFLINE
            machine.updateModelStatus(cur, pack.status).copy(
                loadingModels = pack.status.ready,
                connectionStatus = when {
                    !offline -> cur.connectionStatus
                    !pack.status.ready -> ConnectionStatus.ON_DEVICE_MODELS_MISSING
                    else -> ConnectionStatus.IDLE
                },
                statusBanner = if (offline) null else cur.statusBanner,
            )
        }
        if (!pack.status.ready) return
        val recognition = _state.value.recognition
        val hotwordsFile = File(ctx.filesDir, RecognitionPreferencesStore.HOTWORDS_FILE_NAME)
        onDeviceEngine.initialize(
            pack = pack,
            settings = recognitionSettings(recognition),
            hotwordsFile = hotwordsFile,
        ) { ok, message ->
            scope.launch {
                val offline = _state.value.activeComputeTier == ComputeTier.ON_DEVICE_OFFLINE
                _state.update { cur ->
                    cur.copy(
                        loadingModels = false,
                        connectionStatus = when {
                            !offline -> cur.connectionStatus
                            ok -> ConnectionStatus.ON_DEVICE_READY
                            else -> ConnectionStatus.ERROR
                        },
                        providerReadiness = cur.providerReadiness.copy(onDevice = ok),
                        sessionRequested = cur.sessionRequested && (!offline || ok),
                        statusBanner = if (offline && !ok) message else cur.statusBanner,
                    )
                }
                if (offline && ok && _state.value.sessionRequested && !_state.value.micStreaming) {
                    startRealAudioCapture()
                }
            }
        }
    }

    fun startMdnsDiscovery() {
        val ctx = appContext ?: return
        if (mdnsDiscovery == null) {
            mdnsDiscovery = MdnsDaemonDiscovery(ctx)
        }
        mdnsDiscovery?.start { daemons ->
            _state.update { machine.updateDiscoveredDaemons(it, daemons) }
        }
    }

    fun stopMdnsDiscovery() {
        mdnsDiscovery?.stop()
    }

    fun selectDiscoveredDaemon(daemon: DiscoveredDaemon) {
        updateProviderDraft {
            it.copy(
                draftDaemonUrl = daemon.url,
                draftProvider = ProviderKind.MAC_LAN_DAEMON,
                draftPairingToken = it.draftPairingToken.takeIf { _ -> HoloVoiceDaemonClient.sameCredentialOrigin(it.draftDaemonUrl, daemon.url) }.orEmpty(),
                draftPairingCode = "",
                validationError = null,
            )
        }
    }

    fun claimPairingCode(code: String) {
        val cleaned = code.trim()
        if (cleaned.isEmpty()) return
        val cfg = _state.value.providerConfig
        scope.launch {
            val token = daemonClient.claimPairingCode(cfg.daemonUrl, cleaned)
            if (_state.value.providerConfig.daemonUrl != cfg.daemonUrl) return@launch
            if (token != null) {
                val updated = _state.value.providerConfig.copy(pairingToken = token)
                _state.update {
                    it.copy(
                        providerConfig = updated,
                        providerModal = it.providerModal.copy(draftPairingToken = token, draftPairingCode = ""),
                        statusBanner = RuntimeStrings.pairedWithDaemon(),
                    )
                }
                appContext?.let { HoloVoiceConfigStore.save(it, updated) }
                restartSession(updated)
            } else {
                _state.update { it.copy(statusBanner = RuntimeStrings.pairingRejected()) }
            }
        }
    }

    fun refreshPhoneCompanionPairingUrl() {
        val cfg = _state.value.providerConfig
        val discoveredUrls = _state.value.discoveredDaemons.map { it.url }
        scope.launch {
            // T13: the QR must carry a phone-reachable address, never the default loopback.
            // A configured HTTPS daemon keeps the secure-context companion page; otherwise the
            // T03 LanAddressProbe resolves a real LAN base (configured -> mDNS -> local NIC).
            val configuredHttpsPage = HoloVoiceDaemonClient.phoneBrowserPage(cfg.daemonUrl)
            val resolution = PairingQrPlanner.resolve(
                configuredDaemonUrl = cfg.daemonUrl,
                discoveredDaemonUrls = discoveredUrls,
                configuredHttpsPage = configuredHttpsPage,
            )
            val healthReachable = resolution.baseUrl?.takeIf { !resolution.viaHttpsConfigured }?.let { base ->
                daemonClient.fetchHealth(cfg.copy(daemonUrl = base)) != null
            } ?: false
            val codeConfig = if (resolution.baseUrl != null) cfg.copy(daemonUrl = resolution.baseUrl) else cfg
            val code = daemonClient.requestPairingCode(codeConfig)
            val qrContent = PairingQrPlanner.qrContent(resolution.pageUrl, code)
            val qrState = PairingQrPlanner.state(resolution, qrContent, healthReachable)
            _state.update { cur ->
                if (cur.providerConfig.daemonUrl != cfg.daemonUrl) cur
                else cur.copy(
                    phoneCompanionEndpoint = phoneCompanionReceiver.endpointUrl,
                    phoneCompanionPairingUrl = qrContent,
                    pairingQr = qrState,
                )
            }
        }
    }

    fun refreshTranslatorStatus() {
        val cfg = _state.value.providerConfig
        translationScope.launch {
            val (reachable, detail) = translator.probeTranslator(cfg)
            _state.update {
                if (it.providerConfig != cfg) return@update it
                it.copy(
                    translatorReachable = reachable,
                    translatorStatusDetail = detail,
                )
            }
        }
    }

    fun setComputeTier(tier: ComputeTier) {
        _state.update { machine.setComputeTier(it, tier) }
        val updated = _state.value.providerConfig
        appContext?.let { HoloVoiceConfigStore.save(it, updated) }
        restartSession(updated)
    }

    fun setAudioSourceMode(mode: AudioSourceMode) {
        _state.update { machine.setAudioSourceMode(it, mode) }
        val updated = _state.value.providerConfig
        appContext?.let { HoloVoiceConfigStore.save(it, updated) }
        if (_state.value.micStreaming) {
            startRealAudioCapture()
        }
    }

    fun restartSession(config: ProviderConfig = _state.value.providerConfig) {
        closeSessionInputs()
        if (!_state.value.sessionRequested) {
            _state.update { it.copy(connectionStatus = ConnectionStatus.IDLE, activeComputeTier = config.provider.tier) }
            return
        }
        translator.reset()
        refreshTranslatorStatus()

        if (!_state.value.micPermissionGranted && config.provider != ProviderKind.PHONE_COMPANION) {
            _state.update {
                it.copy(
                    activeComputeTier = config.provider.tier,
                    sessionRequested = false,
                    connectionStatus = ConnectionStatus.PERMISSION_REQUIRED,
                    statusBanner = RuntimeStrings.micPermissionRequired(),
                )
            }
            return
        }

        when (config.provider) {
            ProviderKind.ON_DEVICE_SHERPA -> startOnDeviceOfflineSession(config)
            ProviderKind.MAC_LAN_DAEMON -> startDaemonSession(config, ComputeTier.MAC_LAN)
            ProviderKind.PHONE_COMPANION -> startPhoneCompanionSession(config)
            ProviderKind.OPENAI_REALTIME,
            ProviderKind.DOUBAO_REALTIME,
            ProviderKind.DEEPGRAM_NOVA3,
            -> startCloudRealtimeSession(config)
        }
    }

    private fun startOnDeviceOfflineSession(config: ProviderConfig) {
        if (_state.value.loadingModels) return
        if (!onDeviceEngine.isReady) {
            if (_state.value.modelStatus.ready) {
                refreshOnDeviceModels()
                return
            }
            _state.update {
                it.copy(
                    activeComputeTier = ComputeTier.ON_DEVICE_OFFLINE,
                    sessionRequested = false,
                    connectionStatus = ConnectionStatus.ON_DEVICE_MODELS_MISSING,
                    statusBanner = RuntimeStrings.offlineModelsMissingBanner(),
                )
            }
            return
        }
        _state.update {
            it.copy(
                activeComputeTier = ComputeTier.ON_DEVICE_OFFLINE,
                connectionStatus = ConnectionStatus.ON_DEVICE_READY,
            )
        }
        startRealAudioCapture()
    }

    private fun startDaemonSession(config: ProviderConfig, tier: ComputeTier) {
        val generation = sessionGeneration
        _state.update {
            it.copy(
                activeComputeTier = tier,
                connectionStatus = ConnectionStatus.CONNECTING,
            )
        }

        scope.launch {
            val health = daemonClient.fetchHealth(config)
            if (generation != sessionGeneration || !_state.value.sessionRequested) return@launch
            if (health != null) {
                _state.update { cur ->
                    cur.copy(
                        providerReadiness = health.readiness.copy(onDevice = onDeviceEngine.isReady),
                        translatorReachable = health.readiness.translatorReady || cur.translatorReachable,
                        translatorStatusDetail = if (health.readiness.translatorReady) {
                            RuntimeStrings.translatorDaemonActive(health.readiness.translatorProvider)
                        } else {
                            cur.translatorStatusDetail
                        },
                        statusBanner = RuntimeStrings.connectedToDaemon(health.version, config.provider.displayName),
                    )
                }
                daemonClient.patchConfig(config)
            }
        }

        daemonClient.connectWebSocket(
            config = config,
            sourceRole = "wearer_mic",
            onConnected = {
                if (generation != sessionGeneration || !_state.value.sessionRequested) return@connectWebSocket
                daemonConnected = true
                _state.update { it.copy(connectionStatus = ConnectionStatus.CONNECTED) }
                // Replay buffered 1.0s PCM audio seamlessly into reconnected stream
                val replay = pcmReplayRing.snapshotBytes()
                if (replay.isNotEmpty()) {
                    daemonClient.sendPcmBinary(replay)
                }
                if (tier != ComputeTier.PHONE_COMPANION) startRealAudioCapture()
            },
            onEvent = { event ->
                if (generation != sessionGeneration || !_state.value.sessionRequested) return@connectWebSocket
                _state.update { cur -> machine.applyServerEvent(cur, event) }
                if (event is HoloVoiceProtocol.ServerEvent.CaptionUpdate ||
                    event is HoloVoiceProtocol.ServerEvent.Snapshot
                ) {
                    persistHistoryAsync()
                }
                if (event is HoloVoiceProtocol.ServerEvent.CaptionUpdate && event.segment.translation.isNullOrBlank()) {
                    scheduleTranslationIfNeeded(event.segment)
                }
            },
            onDisconnected = { reason ->
                if (generation == sessionGeneration && _state.value.sessionRequested) {
                    daemonConnected = false
                    handleRemoteTierDisconnect(config, reason ?: RuntimeStrings.daemonUnreachable())
                }
            },
        )
    }

    private fun startPhoneCompanionSession(config: ProviderConfig) {
        val generation = sessionGeneration
        _state.update {
            it.copy(
                activeComputeTier = ComputeTier.PHONE_COMPANION,
                phoneCompanionEndpoint = phoneCompanionReceiver.endpointUrl,
                connectionStatus = ConnectionStatus.CONNECTING,
                statusBanner = RuntimeStrings.phoneCompanionReady(phoneCompanionReceiver.endpointUrl),
            )
        }
        refreshPhoneCompanionPairingUrl()

        // Always start standalone Space Pro LAN WS receiver (:9490) for zero-Mac phone companion streaming
        phoneCompanionReceiver.start(
            scope = scope,
            onClientConnected = { peer ->
                if (generation != sessionGeneration || !_state.value.sessionRequested) return@start
                _state.update {
                    it.copy(
                        phoneCompanionConnected = true, phoneAudioReceived = false,
                        connectionStatus = ConnectionStatus.CONNECTED,
                        statusBanner = RuntimeStrings.phoneCompanionConnected(peer),
                    )
                }
            },
            onAudio = { packet ->
                if (generation != sessionGeneration || !_state.value.sessionRequested) return@start
                phoneCompanionLastSpeakerName = packet.speakerName
                val received = if (onDeviceEngine.isReady) {
                    onDeviceEngine.acceptAudio(packet.floatSamples, packet.samples, packet.rms, packet.timestampMs, generation)
                    true
                } else {
                    daemonClient.sendPcmBinary(packet.pcm16Bytes)
                }
                _state.update { cur -> machine.updateMicRms(cur, packet.rms).copy(
                    phoneAudioReceived = received,
                    connectionStatus = if (received) ConnectionStatus.CONNECTED else ConnectionStatus.ERROR,
                    statusBanner = if (received) null else RuntimeStrings.offlineModelsMissingBanner(),
                ) }
            },
            onClientDisconnected = {
                if (generation != sessionGeneration || !_state.value.sessionRequested) return@start
                _state.update {
                    it.copy(
                        phoneCompanionConnected = false, phoneAudioReceived = false,
                        statusBanner = RuntimeStrings.phoneCompanionDisconnected(),
                    )
                }
            },
            onError = { err ->
                if (generation != sessionGeneration || !_state.value.sessionRequested) return@start
                _state.update { it.copy(statusBanner = err) }
            },
        )

        // Also connect to daemon if reachable so phone -> :9488/companion relays seamlessly
        scope.launch {
            val health = daemonClient.fetchHealth(config)
            if (generation != sessionGeneration || !_state.value.sessionRequested) return@launch
            if (health != null) {
                startDaemonSession(config, ComputeTier.PHONE_COMPANION)
            } else if (onDeviceEngine.isReady) {
                _state.update { it.copy(connectionStatus = ConnectionStatus.ON_DEVICE_READY) }
            } else {
                _state.update { it.copy(connectionStatus = ConnectionStatus.ERROR, statusBanner = RuntimeStrings.offlineModelsMissingBanner()) }
            }
        }
    }

    private fun startCloudRealtimeSession(config: ProviderConfig) {
        val generation = sessionGeneration
        // Direct Cloud Realtime when user supplies a direct API key on Space Pro
        if (config.cloudApiKey.isNotBlank()) {
            _state.update {
                it.copy(
                    activeComputeTier = ComputeTier.CLOUD_REALTIME,
                    connectionStatus = ConnectionStatus.CONNECTING,
                )
            }
            val started = directCloudClient.connect(
                config = config,
                onConnected = {
                    if (generation != sessionGeneration || !_state.value.sessionRequested) return@connect
                    _state.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.CONNECTED,
                            statusBanner = RuntimeStrings.directCloudConnected(config.provider.displayName),
                        )
                    }
                    val replay = pcmReplayRing.snapshotBytes()
                    if (replay.isNotEmpty()) {
                        directCloudClient.sendPcm16kMono(replay)
                    }
                    startRealAudioCapture()
                },
                onCaption = { segment ->
                    if (generation != sessionGeneration || !_state.value.sessionRequested) return@connect
                    _state.update { cur -> machine.ingestCaption(cur, segment) }
                    persistHistoryAsync()
                    scheduleTranslationIfNeeded(segment)
                },
                onDisconnected = { reason ->
                    if (generation == sessionGeneration && _state.value.sessionRequested) {
                        handleRemoteTierDisconnect(config, reason ?: RuntimeStrings.cloudRealtimeClosed())
                    }
                },
            )
            if (started) return
        }

        // Otherwise route Cloud Realtime through Mac daemon (which holds env API keys securely)
        startDaemonSession(config, ComputeTier.CLOUD_REALTIME)
    }

    private fun handleRemoteTierDisconnect(config: ProviderConfig, reason: String) {
        // Failover seamlessly to Tier 1 On-Device Offline with 1.0s PCM replay ring (NEVER demo fake!)
        if (config.provider != ProviderKind.PHONE_COMPANION && config.autoRouteComputeTier && onDeviceEngine.isReady) {
            _state.update {
                it.copy(
                    activeComputeTier = ComputeTier.ON_DEVICE_OFFLINE,
                    connectionStatus = ConnectionStatus.ON_DEVICE_READY,
                    statusBanner = RuntimeStrings.failoverToOnDevice(reason),
                )
            }
            val replayBytes = pcmReplayRing.snapshotBytes()
            if (replayBytes.isNotEmpty()) {
                val shorts = PcmAudioStreamer.littleEndianBytesToShorts(replayBytes)
                val floats = PcmAudioStreamer.shortsToFloatSamples(shorts)
                val rms = PcmAudioStreamer.computeRms(shorts, stereoSplit = false).first
                onDeviceEngine.acceptAudio(floats, shorts, rms, System.currentTimeMillis())
            }
            if (!_state.value.micStreaming) {
                startRealAudioCapture()
            }
        } else {
            stopSession(userRequested = false)
            _state.update {
                it.copy(
                    connectionStatus = ConnectionStatus.ERROR,
                    statusBanner = RuntimeStrings.reconnectingNeedOfflineModels(reason),
                )
            }
        }
    }

    @Synchronized
    private fun startRealAudioCapture(enrollmentOnly: Boolean = false) {
        val capture = headsetMicrophone.acquire(enrollmentOnly) ?: return
        val generation = sessionGeneration
        val ctx = appContext
        val cur = _state.value

        fun failed(error: PcmAudioStreamer.CaptureError, message: String) {
            scope.launch {
                if (headsetMicrophone.active !== capture) return@launch
                if (_state.value.voiceprintModal.stage == VoiceprintStage.RECORDING) failEnrollment(message)
                if (!capture.enrollmentOnly) {
                    stopSession(userRequested = false)
                    _state.update {
                        it.copy(
                            connectionStatus = if (error == PcmAudioStreamer.CaptureError.PERMISSION_REQUIRED) {
                                ConnectionStatus.PERMISSION_REQUIRED
                            } else ConnectionStatus.ERROR,
                            statusBanner = message,
                        )
                    }
                }
            }
        }

        if (ctx == null) {
            failed(PcmAudioStreamer.CaptureError.CONTEXT_MISSING, RuntimeStrings.micContextUnavailable())
            return
        }
        if (!cur.micPermissionGranted) {
            failed(PcmAudioStreamer.CaptureError.PERMISSION_REQUIRED, RuntimeStrings.micPermissionRequired())
            return
        }
        HoloVoiceAudioService.start(ctx, RuntimeStrings.tierLabel(cur.activeComputeTier, ctx)) { started ->
            synchronized(this) {
                if (headsetMicrophone.active !== capture) return@start
                if (!started) {
                    failed(PcmAudioStreamer.CaptureError.AUDIO_RECORD_UNAVAILABLE, RuntimeStrings.micStartFailed())
                    return@start
                }
                audioStreamer.start(
                    scope = scope,
                    context = ctx,
                    sourceMode = cur.providerConfig.audioSourceMode,
                    stereoSplit = !capture.enrollmentOnly && cur.providerConfig.dualChannelStereoSplit,
                    onChunk = { chunk ->
                        if (headsetMicrophone.active === capture && generation == sessionGeneration) {
                            handleAudioChunk(chunk, capture.enrollmentOnly, generation)
                        }
                    },
                    onError = ::failed,
                )
                // T14: publish occupancy and request audio focus so preemption/recovery reaches
                // the mic capsule and the pure coexistence state machine.
                micCoexistence.reduce(
                    MicCoexistenceEvent.CaptureStarted(
                        enrollmentOnly = capture.enrollmentOnly,
                        sourceModeWire = cur.providerConfig.audioSourceMode.wireId,
                    ),
                )
                pushMicStatus()
                audioFocusGate.request(
                    context = ctx,
                    onLossTransient = {
                        micCoexistence.reduce(MicCoexistenceEvent.FocusLossTransient)
                        pushMicStatus()
                    },
                    onLoss = {
                        micCoexistence.reduce(MicCoexistenceEvent.FocusLoss)
                        pushMicStatus()
                    },
                    onGain = {
                        micCoexistence.reduce(MicCoexistenceEvent.FocusRegained)
                        pushMicStatus()
                    },
                )
            }
        }
    }

    @Synchronized
    private fun stopAudioCapture(enrollmentOnly: Boolean = false) {
        if (!headsetMicrophone.release(enrollmentOnly)) return
        audioStreamer.stop()
        appContext?.let {
            HoloVoiceAudioService.stop(it)
            audioFocusGate.abandon(it)
        }
        micCoexistence.reduce(MicCoexistenceEvent.CaptureStopped)
        pushMicStatus()
        if (_state.value.micStreaming) _state.update { machine.setMicStreaming(it, false) }
    }

    private fun pushMicStatus() {
        val status = micCoexistence.status
        _state.update { it.copy(micStatus = status) }
    }

    private fun handleAudioChunk(chunk: PcmAudioStreamer.AudioChunk, enrollmentOnly: Boolean, generation: Long) {
        val cur = _state.value
        val monoShorts = if (chunk.channels == 2) PcmAudioStreamer.downmixStereoToMono(chunk.samples) else chunk.samples
        if (cur.voiceprintModal.stage == VoiceprintStage.RECORDING) {
            if (daemonEnrollingActive) {
                handleDaemonEnrollmentChunk(monoShorts, chunk.rms)
            } else if (onDeviceEngine.hasSpeakerExtractor) {
                onDeviceEngine.acceptEnrollmentAudio(chunk.floatSamples, monoShorts, chunk.rms)
            }
        }
        // Enrollment-only recordings must never reach captions, their level meter, or the failover replay buffer.
        if (enrollmentOnly || !cur.sessionRequested || cur.activeComputeTier == ComputeTier.PHONE_COMPANION) return
        _state.update { machine.updateMicRms(machine.setMicStreaming(it, true), chunk.rms) }
        val monoBytes = if (chunk.channels == 2) PcmAudioStreamer.shortsToLittleEndianBytes(monoShorts) else chunk.pcm16Bytes
        pcmReplayRing.append(monoBytes)

        when (cur.activeComputeTier) {
            ComputeTier.ON_DEVICE_OFFLINE -> {
                onDeviceEngine.acceptAudio(chunk.floatSamples, monoShorts, chunk.rms, chunk.timestampMs, generation)
            }

            ComputeTier.MAC_LAN -> {
                if (cur.connectionStatus == ConnectionStatus.CONNECTED) {
                    daemonClient.sendPcmBinary(chunk.pcm16Bytes)
                }
                emitEnergyVadFallback(chunk.rms, chunk.timestampMs)
            }

            ComputeTier.PHONE_COMPANION -> Unit

            ComputeTier.CLOUD_REALTIME -> {
                if (cur.providerConfig.cloudApiKey.isNotBlank()) {
                    directCloudClient.sendPcm16kMono(monoBytes)
                } else if (cur.connectionStatus == ConnectionStatus.CONNECTED) {
                    daemonClient.sendPcmBinary(chunk.pcm16Bytes)
                }
                emitEnergyVadFallback(chunk.rms, chunk.timestampMs)
            }
        }
    }

    private fun emitEnergyVadFallback(rms: Float, timestampMs: Long) {
        val speechActive = rms >= 0.025f
        _state.update { machine.updateVadTelemetry(it, speechActive, rms, timestampMs) }
        _vadTelemetry.tryEmit(
            VadTelemetry(
                active = speechActive,
                energy = rms,
                timestampMs = timestampMs,
                activeSpeakerId = _state.value.latestSpeakerId,
            ),
        )
    }

    private fun scheduleTranslationIfNeeded(segment: CaptionSegment) {
        val cfg = _state.value.providerConfig
        if (!cfg.bilingualEnabled || !segment.translation.isNullOrBlank()) return
        translationScope.launch {
            val result = translator.translateUtterance(
                utteranceId = segment.utteranceId,
                text = segment.text,
                sourceLang = segment.lang,
                isFinal = segment.isFinal,
                config = cfg,
            )
            if (result != null) {
                _state.update { cur ->
                    if (cur.providerConfig != cfg) return@update cur
                    machine.attachTranslation(
                        state = cur,
                        utteranceId = result.utteranceId,
                        translation = result.translatedText,
                        targetLang = result.targetLang,
                        isPartial = result.isPartial,
                    ).copy(translatorReachable = true)
                }
            }
        }
    }

    // ---- Mode & Spatial Controls ----

    fun setOptionsOpen(open: Boolean) {
        _state.update { it.copy(optionsOpen = open) }
    }

    fun switchMode(mode: DisplayMode) {
        _state.update { machine.switchMode(it, mode) }
    }

    fun toggleBilingual() {
        _state.update { machine.toggleBilingual(it) }
        val cfg = _state.value.providerConfig
        appContext?.let { HoloVoiceConfigStore.save(it, cfg) }
        daemonClient.sendProviderSelect(cfg.provider, cfg.targetLang, cfg.bilingualEnabled)
        refreshTranslatorStatus()
    }

    fun stopSession() = stopSession(userRequested = true)

    private fun stopSession(userRequested: Boolean) {
        val active = _state.value
        if (userRequested && !active.sessionRequested && !active.micStreaming) return
        val drain = if (userRequested) CompletableDeferred<Unit>() else null
        stopDrain = drain
        pendingMicAction = null
        _state.update {
            val stopped = if (userRequested) machine.retainStoppedPartials(it) else it
            stopped.copy(sessionRequested = false, phoneCompanionConnected = false, phoneAudioReceived = false,
                connectionStatus = ConnectionStatus.IDLE, statusBanner = null,
                vadActive = false, vadEnergy = 0f)
        }
        if (userRequested) persistHistoryAsync()
        closeSessionInputs(drain)
    }

    private fun closeSessionInputs(drain: CompletableDeferred<Unit>? = null) {
        // Invalidate callbacks from closing sockets before preparing the next provider.
        sessionGeneration++
        if (drain == null) {
            stopDrain = null
            onDeviceEngine.resetSession(sessionGeneration)
            _state.update { it.copy(activePartialBySpeaker = emptyMap()) }
        } else {
            onDeviceEngine.finishSession { drain.complete(Unit) }
        }
        daemonConnected = false
        if (_state.value.voiceprintModal.stage == VoiceprintStage.RECORDING) closeVoiceprintModal()
        daemonClient.disconnectWebSocket()
        directCloudClient.disconnect()
        phoneCompanionReceiver.stop()
        stopAudioCapture()
        pcmReplayRing.clear()
        _state.update { it.copy(phoneCompanionConnected = false, phoneAudioReceived = false) }
    }

    fun updateHeadPose(yawDeg: Float, pitchDeg: Float) {
        _state.update { machine.updateHeadPose(it, yawDeg, pitchDeg) }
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

    fun applyTrackedFaceAnchor(speakerId: String, anchor: SpatialAnchor3D, faceTrackId: String? = null) {
        _state.update { machine.applyTrackedFaceAnchor(it, speakerId, anchor, faceTrackId) }
    }

    fun pinSpeakerAtGaze(
        speakerId: String,
        headYawDeg: Float = _state.value.viewerYawDeg,
        headPitchDeg: Float = _state.value.viewerPitchDeg,
        distanceM: Float = 1.65f,
    ) {
        _state.update {
            machine.pinSpeakerAtCurrentGaze(it, speakerId, headYawDeg, headPitchDeg, distanceM)
        }
        val pinnedAnchor = _state.value.speakers.firstOrNull { it.id == speakerId }?.anchor ?: return
        daemonClient.sendSpeakerAnchor(speakerId, pinnedAnchor)
        persistSpeakersAsync()
        scope.launch {
            val worldUuid = PicoWorldAnchorBridge.tryCreateWorldAnchor(speakerId, pinnedAnchor)
            if (worldUuid != null) {
                _state.update { cur ->
                    machine.pinSpeakerAtCurrentGaze(
                        state = cur,
                        speakerId = speakerId,
                        headYawDeg = headYawDeg,
                        headPitchDeg = headPitchDeg,
                        distanceM = pinnedAnchor.distanceM,
                        worldAnchorUuid = worldUuid,
                    )
                }
                persistSpeakersAsync()
            }
            if (_state.value.activeComputeTier == ComputeTier.MAC_LAN) {
                daemonClient.postSpeakerAnchor(_state.value.providerConfig, speakerId, pinnedAnchor)
            }
        }
    }

    fun unpinSpeaker(speakerId: String) {
        val oldUuid = _state.value.speakers.firstOrNull { it.id == speakerId }?.anchor?.worldAnchorUuid
        _state.update { machine.unpinSpeaker(it, speakerId) }
        val updated = _state.value.speakers.firstOrNull { it.id == speakerId }?.anchor ?: return
        daemonClient.sendSpeakerAnchor(speakerId, updated)
        persistSpeakersAsync()
        if (!oldUuid.isNullOrBlank()) {
            scope.launch { PicoWorldAnchorBridge.tryRemoveWorldAnchor(oldUuid) }
        }
    }

    fun togglePinSpeaker(speakerId: String) {
        val current = _state.value.speakers.firstOrNull { it.id == speakerId } ?: return
        if (current.anchor.pinned) {
            unpinSpeaker(speakerId)
        } else {
            pinSpeakerAtGaze(speakerId)
        }
    }

    fun assignSpeakerSeat(speakerId: String, azimuthDeg: Float, distanceM: Float = 1.65f) {
        _state.update { machine.assignSpeakerSeat(it, speakerId, azimuthDeg, distanceM) }
        val updated = _state.value.speakers.firstOrNull { it.id == speakerId }?.anchor ?: return
        daemonClient.sendSpeakerAnchor(speakerId, updated)
        persistSpeakersAsync()
    }

    // ---- Galgame Mode ----

    fun toggleGalgameBacklog() {
        _state.update { machine.toggleGalgameBacklog(it) }
    }

    /**
     * T16 — pin/unpin a quote from the galgame frame or backlog. A rolling partial is resolved
     * to its locked final by utterance id so the bookmark key matches the persisted transcript row.
     * The updated record list is persisted asynchronously by [BookmarkStore].
     */
    fun toggleBookmarkSegment(segment: CaptionSegment) {
        val canonical = _state.value.segments
            .lastOrNull { it.utteranceId == segment.utteranceId && it.isFinal }
            ?: segment
        _state.update { machine.toggleBookmark(it, canonical) }
        val snapshot = _state.value.bookmarks
        scope.launch(Dispatchers.IO) { bookmarkStore?.save(snapshot) }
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
            syncSpeakerRename(targetId, newName)
        }
    }

    fun renameSpeakerQuick(speakerId: String, newName: String) {
        val cleaned = newName.trim()
        if (cleaned.isEmpty()) return
        _state.update { machine.renameSpeakerDirect(it, speakerId, cleaned) }
        syncSpeakerRename(speakerId, cleaned)
    }

    private fun syncSpeakerRename(speakerId: String, newName: String) {
        persistSpeakersAsync()
        daemonClient.sendSpeakerRename(speakerId, newName)
        if (_state.value.activeComputeTier == ComputeTier.MAC_LAN) {
            scope.launch {
                daemonClient.patchSpeakerName(_state.value.providerConfig, speakerId, newName)
            }
        }
    }

    fun cancelRenameSpeaker() {
        _state.update { machine.cancelRenameSpeaker(it) }
    }

    // ---- T15 caption editing & speaker management ----

    /** Persists a user text correction for a finalized caption segment. */
    fun editCaptionText(segmentId: String, newText: String) {
        _state.update { machine.editSegmentText(it, segmentId, newText) }
        persistHistoryAsync()
    }

    /** Changes a speaker's display color and persists the roster. */
    fun setSpeakerColor(speakerId: String, colorHex: String) {
        _state.update { machine.setSpeakerColor(it, speakerId, colorHex) }
        persistSpeakersAsync()
    }

    /**
     * Merges [sourceId] into [targetId] locally (segments/partials/bookmarks/profiles) and
     * persists. The merge is also propagated to the Mac/LAN daemon via the `speaker.merge`
     * WS frame (contract A-T15); on the MAC_LAN tier the HTTP merge route is used as a
     * fallback, mirroring speaker rename. The local merge is authoritative on the headset
     * and survives restart via VoiceprintStore/TranscriptHistoryStore even when no daemon
     * socket is connected.
     */
    fun mergeSpeakers(sourceId: String, targetId: String) {
        _state.update { machine.mergeSpeakers(it, sourceId, targetId) }
        persistSpeakersAsync()
        persistHistoryAsync()
        daemonClient.sendSpeakerMerge(sourceId, targetId)
        if (_state.value.activeComputeTier == ComputeTier.MAC_LAN) {
            scope.launch {
                daemonClient.postSpeakerMerge(_state.value.providerConfig, sourceId, targetId)
            }
        }
    }

    fun exportTranscript(format: ExportFormat) {
        if (_state.value.exportSaveState.busy) return
        val drain = stopDrain
        if (drain != null && !drain.isCompleted) {
            val stopped = _state.value
            val generation = sessionGeneration
            setExportStatus(ExportSaveState.PREPARING)
            scope.launch {
                // Preserve the user's visible text if the native model is slow or the next source has started.
                withTimeoutOrNull(1500L) { drain.await() }
                val source = if (sessionGeneration == generation) stopped.copy(segments = _state.value.segments) else stopped
                beginExport(format, source)
            }
            return
        }
        beginExport(format, _state.value)
    }

    private fun beginExport(format: ExportFormat, source: HoloVoiceUiState) {
        discardExportDraft()
        val preview = machine.generateExportPreview(source, format)
        val content = preview.exportPreviewContent ?: return
        _state.update { it.copy(exportPreviewContent = content, exportPreviewFormat = format, exportSaveState = ExportSaveState.READY) }
        exportDraft = TranscriptDocument.create(format, content)
        saveExportPreview()
    }

    fun saveExportPreview() {
        if (_state.value.exportSaveState.busy) return
        var draft = exportDraft ?: return
        if (_state.value.exportSaveState == ExportSaveState.SAVED) {
            draft = TranscriptDocument.create(draft.format, draft.text)
            exportDraft = draft
        }
        val ctx = appContext
        if (ctx == null) { setExportStatus(ExportSaveState.FAILED); return }
        setExportStatus(ExportSaveState.CHOOSING)
        scope.launch {
            // A cache write failure must not prevent an in-memory snapshot from being saved.
            withContext(Dispatchers.IO) { runCatching { ExportDraftCache(ctx.cacheDir).remember(draft) } }
            if (exportDraft !== draft) return@launch
            if (!LaunchActivity.chooseExportDestination(draft)) setExportStatus(ExportSaveState.FAILED)
        }
    }

    fun onExportDestination(name: String, uri: Uri?, cancelled: Boolean, approved: Boolean) {
        if (TranscriptDocument.formatForName(name) == null) return
        val existing = exportDraft
        if (existing != null && (existing.name != name || _state.value.exportSaveState != ExportSaveState.CHOOSING)) return
        val ctx = appContext ?: return
        setExportStatus(ExportSaveState.WRITING)
        scope.launch {
            val cache = ExportDraftCache(ctx.cacheDir)
            val draft = existing ?: withContext(Dispatchers.IO) { runCatching { cache.restore(name) }.getOrNull() }
            if (draft == null) {
                _state.update { it.copy(statusBanner = ctx.getString(dev.holovoice.xr.R.string.export_snapshot_gone)) }
                setExportStatus(ExportSaveState.FAILED)
                return@launch
            }
            exportDraft = draft
            _state.update {
                it.copy(exportPreviewContent = draft.text, exportPreviewFormat = draft.format,
                    displayMode = if (existing == null) DisplayMode.FEISHU_CALM else it.displayMode,
                    transcriptDrawerOpen = if (existing == null) true else it.transcriptDrawerOpen)
            }
            if (cancelled) { setExportStatus(ExportSaveState.CANCELLED); return@launch }
            if (!approved || uri?.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
                setExportStatus(ExportSaveState.FAILED)
                return@launch
            }
            val saved = withContext(Dispatchers.IO) {
                try {
                    draft.save { ctx.contentResolver.openOutputStream(uri, "wt") }
                    runCatching { cache.forget(draft.name) }
                    true
                } catch (_: Exception) { false }
            }
            if (exportDraft === draft) setExportStatus(if (saved) ExportSaveState.SAVED else ExportSaveState.FAILED)
        }
    }

    private fun setExportStatus(status: ExportSaveState) = _state.update { it.copy(exportSaveState = status) }

    private fun discardExportDraft() {
        val name = exportDraft?.name ?: return
        exportDraft = null
        appContext?.let { ctx -> scope.launch(Dispatchers.IO) { ExportDraftCache(ctx.cacheDir).forget(name) } }
    }

    fun closeExportPreview() {
        if (_state.value.exportSaveState.busy) return
        discardExportDraft()
        _state.update { machine.closeExportPreview(it) }
    }

    // ---- Real >=2.5s VAD-Gated CAM++ Voiceprint Enrollment (ZERO Sine Waves!) ----

    fun openVoiceprintModal() {
        _state.update { machine.openVoiceprintModal(it) }
    }

    fun startVoiceprintEnrollment(requestPermission: (() -> Boolean)? = null) {
        val cur = _state.value
        if (!cur.micPermissionGranted) {
            pendingMicAction = MicrophoneAction.ENROLLMENT
            if (requestPermission?.invoke() != true) {
                pendingMicAction = null
                failEnrollment(RuntimeStrings.enrollNeedsMicPermission())
            }
            return
        }
        if (cur.voiceprintModal.stage == VoiceprintStage.RECORDING) return
        val localExtractorReady = onDeviceEngine.isReady && onDeviceEngine.hasSpeakerExtractor
        if (!localExtractorReady && !daemonConnected) {
            _state.update { machine.failVoiceprintEnrollment(it, RuntimeStrings.enrollNeedsCamppOrDaemon()) }
            return
        }
        _state.update { machine.startVoiceprintRecording(it) }
        val generation = ++enrollmentGeneration

        if (localExtractorReady) {
            daemonEnrollingActive = false
            onDeviceEngine.startVoiceprintEnrollment(
                targetVoicedMs = 2500L,
                onProgress = progress@{ prog ->
                    if (generation != enrollmentGeneration) return@progress
                    _state.update {
                        machine.updateVoiceprintProgress(
                            state = it,
                            voicedDurationMs = prog.voicedDurationMs,
                            rms = prog.rms,
                            vadActive = prog.vadActive,
                        )
                    }
                },
                onComplete = { result ->
                    scope.launch {
                        if (generation != enrollmentGeneration) return@launch
                        stopAudioCapture(enrollmentOnly = true)
                        _state.update { machine.completeVoiceprintEnrollment(it, result.embedding, result.confidence) }
                        persistSpeakersAsync()
                        if (daemonConnected) {
                            val curState = _state.value
                            daemonClient.enrollVoiceprint(
                                config = curState.providerConfig,
                                speakerId = SpeakerClusteringEngine.SELF_SPEAKER_ID,
                                name = curState.selfSpeaker.name,
                                durationMs = result.voicedDurationMs,
                                pcmBytes = PcmAudioStreamer.shortsToLittleEndianBytes(result.pcmSamples),
                                embedding = result.embedding,
                            )
                        }
                    }
                },
                onFailed = { message ->
                    scope.launch { if (generation == enrollmentGeneration) failEnrollment(message) }
                },
            )
        } else {
            synchronized(daemonEnrollShorts) { daemonEnrollShorts.clear() }
            daemonEnrollingActive = true
        }
        startRealAudioCapture(enrollmentOnly = true)
    }

    private fun handleDaemonEnrollmentChunk(monoShorts: ShortArray, rms: Float) {
        val generation = enrollmentGeneration
        val isVoiced = rms >= 0.022f
        val voicedMs: Long
        var completedPcm: ShortArray? = null
        synchronized(daemonEnrollShorts) {
            if (!daemonEnrollingActive || generation != enrollmentGeneration) return
            if (isVoiced) {
                for (s in monoShorts) {
                    if (daemonEnrollShorts.size < 48_000) daemonEnrollShorts.add(s)
                }
            }
            voicedMs = (daemonEnrollShorts.size.toLong() * 1000L) / 16_000L
            if (voicedMs >= 2500L) {
                completedPcm = daemonEnrollShorts.toShortArray()
                daemonEnrollShorts.clear()
                daemonEnrollingActive = false
            }
        }
        _state.update {
            machine.updateVoiceprintProgress(it, voicedMs, rms, isVoiced)
        }
        val pcm = completedPcm ?: return
        scope.launch {
            if (generation != enrollmentGeneration) return@launch
            stopAudioCapture(enrollmentOnly = true)
            val ok = daemonClient.enrollVoiceprint(
                config = _state.value.providerConfig,
                speakerId = SpeakerClusteringEngine.SELF_SPEAKER_ID,
                name = _state.value.selfSpeaker.name,
                durationMs = voicedMs,
                pcmBytes = PcmAudioStreamer.shortsToLittleEndianBytes(pcm),
            )
            if (generation != enrollmentGeneration) return@launch
            if (ok) {
                _state.update {
                    machine.completeVoiceprintEnrollment(it, emptyList(), confidence = 0.94f)
                }
                persistSpeakersAsync()
            } else {
                _state.update {
                    machine.failVoiceprintEnrollment(it, RuntimeStrings.enrollDaemonRejected())
                }
            }
        }
    }

    private fun cancelEnrollment() {
        if (pendingMicAction == MicrophoneAction.ENROLLMENT) pendingMicAction = null
        enrollmentGeneration++
        synchronized(daemonEnrollShorts) {
            daemonEnrollingActive = false
            daemonEnrollShorts.clear()
        }
        onDeviceEngine.cancelVoiceprintEnrollment()
        stopAudioCapture(enrollmentOnly = true)
    }

    private fun failEnrollment(message: String) {
        cancelEnrollment()
        _state.update { machine.failVoiceprintEnrollment(it, message) }
    }

    fun resetVoiceprint() {
        cancelEnrollment()
        _state.update { machine.resetVoiceprint(it) }
        scope.launch(Dispatchers.IO) {
            voiceprintStore?.clearSelfVoiceprint()
        }
    }

    fun closeVoiceprintModal() {
        cancelEnrollment()
        _state.update { machine.closeVoiceprintModal(it) }
    }

    // ---- Provider, Compute Tier & Translation Settings Modal ----

    fun openProviderModal() {
        _state.update { machine.openProviderModal(it) }
        refreshTranslatorStatus()
    }

    fun updateProviderDraft(transform: (ProviderModalState) -> ProviderModalState) {
        _state.update { machine.updateProviderModal(it, transform) }
    }

    fun applyProviderModal() {
        val before = _state.value.providerConfig
        val pendingPairCode = _state.value.providerModal.draftPairingCode.trim()
        _state.update { machine.applyProviderModal(it) }
        val after = _state.value.providerConfig
        if (_state.value.providerModal.validationError == null) {
            appContext?.let { HoloVoiceConfigStore.save(it, after) }
            if (pendingPairCode.isNotEmpty() && after.pairingToken.isBlank()) {
                claimPairingCode(pendingPairCode)
            } else if (before != after) {
                restartSession(after)
                if (!_state.value.sessionRequested) refreshTranslatorStatus()
            } else {
                refreshTranslatorStatus()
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

    private fun persistSpeakersAsync() {
        val snapshot = _state.value.speakers
        scope.launch(Dispatchers.IO) {
            voiceprintStore?.saveSpeakers(snapshot)
        }
    }

    companion object {
        val shared: HoloVoiceController by lazy { HoloVoiceController() }
    }
}
