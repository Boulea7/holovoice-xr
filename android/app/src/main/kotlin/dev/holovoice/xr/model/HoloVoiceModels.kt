package dev.holovoice.xr.model

/**
 * Primary display modes exposed in the collapsed leading vertical rail (strictly <= 3 views).
 */
enum class DisplayMode {
    SPATIAL_MR,
    GALGAME_VN,
    FEISHU_CALM,
}

/**
 * Four-tier compute routing hierarchy for HoloVoice XR:
 * - ON_DEVICE_OFFLINE: 100% zero-network ARM64 sherpa-onnx v2.0.3 on Space Pro
 * - MAC_LAN: LAN / ADB-reverse Mac or PC holovoice-daemon (:9488)
 * - PHONE_COMPANION: Interlocutor phone companion mic WebSocket stream
 * - CLOUD_REALTIME: OpenAI Realtime GA / Doubao SAUC v3 / Deepgram Nova-3
 */
enum class ComputeTier(
    val wireId: String,
    val labelZh: String,
    val labelEn: String,
) {
    ON_DEVICE_OFFLINE("on_device", "离线端侧", "On-Device"),
    MAC_LAN("local_mac", "Mac算力", "Mac LAN"),
    PHONE_COMPANION("phone_companion", "手机伴侣", "Phone Mic"),
    CLOUD_REALTIME("cloud_realtime", "云端实时", "Cloud Live");

    companion object {
        fun fromWire(value: String?): ComputeTier? = when (value?.trim()?.lowercase()) {
            "on_device", "on_device_offline", "offline", "device" -> ON_DEVICE_OFFLINE
            "local_mac", "mac_lan", "local", "mac", "daemon" -> MAC_LAN
            "phone_companion", "phone", "interlocutor_mic", "companion" -> PHONE_COMPANION
            "cloud_realtime", "cloud", "openai", "doubao", "deepgram" -> CLOUD_REALTIME
            else -> null
        }
    }
}

/**
 * Selectable Android AudioRecord sources that preserve interlocutor voices in front of the headset.
 * Deliberately avoids VOICE_COMMUNICATION aggressive headset beamforming / far-field suppression.
 */
enum class AudioSourceMode(
    val wireId: String,
    val labelZh: String,
    val labelEn: String,
) {
    UNPROCESSED("unprocessed", "原始拾音 (推荐)", "Unprocessed"),
    CAMCORDER("camcorder", "环境麦克风", "Camcorder"),
    MIC("mic", "标准麦克风", "Standard Mic");

    companion object {
        fun fromWire(value: String?): AudioSourceMode = when (value?.trim()?.lowercase()) {
            "camcorder" -> CAMCORDER
            "mic", "default" -> MIC
            else -> UNPROCESSED
        }
    }
}

/**
 * Supported ASR / realtime transcription backends across all four compute tiers.
 * Zero demo simulators — all tiers operate on real microphone audio.
 * Credentials are strictly supplied via daemon environment variables or private local app storage.
 */
enum class ProviderKind(
    val wireId: String,
    val displayName: String,
    val endpointHint: String,
    val protocolNote: String,
    val tier: ComputeTier,
) {
    ON_DEVICE_SHERPA(
        wireId = "on_device",
        displayName = "On-Device Offline (sherpa-onnx)",
        endpointHint = "offline://sherpa-onnx-v2.0.3",
        protocolNote = "Zero-network ARM64 TEN-VAD + X-ASR 480ms + SenseVoice + CAM++ 192d",
        tier = ComputeTier.ON_DEVICE_OFFLINE,
    ),
    MAC_LAN_DAEMON(
        wireId = "local",
        displayName = "Mac / PC LAN Offload",
        endpointHint = "http://127.0.0.1:9488",
        protocolNote = "mDNS _holovoice._tcp / ADB reverse (:9488) with 1s PCM replay failover",
        tier = ComputeTier.MAC_LAN,
    ),
    PHONE_COMPANION(
        wireId = "phone_companion",
        displayName = "Phone Companion Mic",
        endpointHint = "ws://127.0.0.1:9488/ws/companion",
        protocolNote = "Interlocutor phone mic stream (source_role=interlocutor_mic)",
        tier = ComputeTier.PHONE_COMPANION,
    ),
    OPENAI_REALTIME(
        wireId = "openai",
        displayName = "OpenAI GPT Realtime",
        endpointHint = "wss://api.openai.com/v1/realtime?intent=transcription",
        protocolNote = "GA Realtime WS (PCM16 24kHz) via daemon or direct API key",
        tier = ComputeTier.CLOUD_REALTIME,
    ),
    DOUBAO_REALTIME(
        wireId = "doubao",
        displayName = "Doubao SAUC v3",
        endpointHint = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async",
        protocolNote = "Volcengine SAUC v3 (PCM16 16kHz, definite lock) via daemon or direct key",
        tier = ComputeTier.CLOUD_REALTIME,
    ),
    DEEPGRAM_NOVA3(
        wireId = "deepgram",
        displayName = "Deepgram Nova-3",
        endpointHint = "wss://api.deepgram.com/v1/listen",
        protocolNote = "Nova-3 streaming multilingual ASR via daemon or direct key",
        tier = ComputeTier.CLOUD_REALTIME,
    );

    val requiresDaemonOrCloud: Boolean
        get() = this != ON_DEVICE_SHERPA

    companion object {
        fun fromWire(value: String?): ProviderKind = when (value?.trim()?.lowercase()) {
            "on_device", "ondevice", "offline", "sherpa_ondevice" -> ON_DEVICE_SHERPA
            "local", "local_sherpa_onnx", "sherpa", "sherpa-onnx", "whisper", "mac", "local_mac" -> MAC_LAN_DAEMON
            "phone", "phone_companion", "companion", "interlocutor_mic" -> PHONE_COMPANION
            "openai", "openai_realtime", "gpt", "gpt_realtime" -> OPENAI_REALTIME
            "doubao", "doubao_realtime", "volcengine", "sauc" -> DOUBAO_REALTIME
            "deepgram", "deepgram_nova3", "nova3", "nova-3" -> DEEPGRAM_NOVA3
            else -> ON_DEVICE_SHERPA
        }
    }
}

/**
 * Decoupled, GMS-free real-time translation backends (never uses Google ML Kit Translate).
 */
enum class TranslationBackend(
    val wireId: String,
    val labelZh: String,
    val labelEn: String,
) {
    AUTO("auto", "自动选择", "Auto"),
    LOCAL_LLM("local_llm", "本地模型 (HY-MT / Ollama / MLX)", "Local OpenAI-API (HY-MT/Ollama/MLX)"),
    OPENAI("openai", "OpenAI 实时翻译", "OpenAI"),
    DOUBAO("doubao", "豆包翻译", "Doubao"),
    DEEPL("deepl", "DeepL", "DeepL"),
    CUSTOM("custom", "自定义兼容接口", "Custom OpenAI-Compatible"),
    OFF("none", "关闭翻译", "Off");

    companion object {
        fun fromWire(value: String?): TranslationBackend = when (value?.trim()?.lowercase()) {
            "local", "local_llm", "ollama", "mlx", "hymt", "hy-mt" -> LOCAL_LLM
            "openai" -> OPENAI
            "doubao", "volcengine" -> DOUBAO
            "deepl" -> DEEPL
            "custom" -> CUSTOM
            "none", "off", "disabled" -> OFF
            else -> AUTO
        }
    }
}

enum class SpeakerRole(val wireId: String) {
    SELF("self"),
    INTERLOCUTOR("interlocutor");

    companion object {
        fun fromWire(value: String?, isSelf: Boolean = false): SpeakerRole =
            if (isSelf || value?.trim()?.lowercase() == "self") SELF else INTERLOCUTOR
    }
}

data class NormalizedFaceBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val confidence: Float = 0.9f,
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val height: Float get() = (bottom - top).coerceAtLeast(0.05f)
}

/**
 * 3D room anchor positioned cleanly at a speaker's upper-chest offset (cranium-derived, never bouncing on jaw motion).
 */
data class SpatialAnchor3D(
    val azimuthDeg: Float = 0f,
    val elevationDeg: Float = -6f,
    val distanceM: Float = 1.65f,
    val pinned: Boolean = false,
    val x: Float = 0f,
    val y: Float = -0.35f,
    val z: Float = -1.65f,
    val worldAnchorUuid: String? = null,
    val anchorSource: String = "seat",
    val faceTrackId: String? = null,
)

enum class FovVisibility {
    IN_FOV,
    OFF_FOV_LEFT,
    OFF_FOV_RIGHT,
}

data class SpeakerProjection(
    val speakerId: String,
    val relativeAzimuthDeg: Float,
    val normalizedX: Float,
    val normalizedY: Float,
    val visibility: FovVisibility,
    val distanceM: Float,
    val smoothedX: Float,
    val smoothedY: Float,
    val smoothedZ: Float,
)

data class SpeakerProfile(
    val id: String,
    val name: String,
    val role: SpeakerRole = SpeakerRole.INTERLOCUTOR,
    val colorHex: String = "#A78BFA",
    val enrolled: Boolean = false,
    val confidence: Float = 0.9f,
    val anchor: SpatialAnchor3D = SpatialAnchor3D(),
    val active: Boolean = false,
    val lastSpokeMs: Long = 0L,
    val voiceprintVector: List<Float> = emptyList(),
) {
    val isSelf: Boolean get() = role == SpeakerRole.SELF
}

data class CaptionSegment(
    val id: String,
    val utteranceId: String,
    val speakerId: String,
    val speakerName: String,
    val isSelf: Boolean,
    val text: String,
    val translation: String? = null,
    val lang: String = "zh",
    val targetLang: String? = "en",
    val isFinal: Boolean = false,
    val confidence: Float = 0.94f,
    val emotion: String? = null,
    // T17 — stable non-speech event ids (laughter/applause/music/cough/cry/breath/...),
    // produced by the T24 on-device engine and (after the B protocol contract) server events.
    val events: List<String> = emptyList(),
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val anchor: SpatialAnchor3D? = null,
    val computeTier: ComputeTier = ComputeTier.ON_DEVICE_OFFLINE,
    val sourceRole: String? = null,
    val translatedPartial: Boolean = false,
    val retainedAtStop: Boolean = false,
    // T15 — user corrected the transcript text in the editor; kept for history/export provenance.
    val edited: Boolean = false,
)

enum class ConnectionStatus {
    IDLE,
    PERMISSION_REQUIRED,
    ON_DEVICE_MODELS_MISSING,
    ON_DEVICE_READY,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

data class DiscoveredDaemon(
    val name: String,
    val host: String,
    val port: Int,
    val url: String,
    val provider: String = "local",
    val version: String = "",
    val authRequired: Boolean = false,
)

data class VadTelemetry(
    val active: Boolean = false,
    val energy: Float = 0f,
    val timestampMs: Long = 0L,
    val activeSpeakerId: String? = null,
)

data class OnDeviceModelStatus(
    val modelsDir: String = "",
    val ready: Boolean = false,
    val vadReady: Boolean = false,
    val streamingAsrReady: Boolean = false,
    val senseVoiceReady: Boolean = false,
    val speakerIdReady: Boolean = false,
    val missingFiles: List<String> = emptyList(),
    val activeVadName: String = "none",
)

data class ProviderReadiness(
    val onDevice: Boolean = false,
    val local: Boolean = false,
    val openai: Boolean = false,
    val doubao: Boolean = false,
    val deepgram: Boolean = false,
    val translatorReady: Boolean = false,
    val translatorProvider: String = "none",
    val localSetupGuide: String? = null,
)

data class ProviderConfig(
    val daemonUrl: String = "http://127.0.0.1:9488",
    val provider: ProviderKind = ProviderKind.ON_DEVICE_SHERPA,
    val autoRouteComputeTier: Boolean = true,
    val audioSourceMode: AudioSourceMode = AudioSourceMode.UNPROCESSED,
    val targetLang: String = "en",
    val bilingualEnabled: Boolean = true,
    val dualChannelStereoSplit: Boolean = false,
    val openaiBaseUrl: String = "wss://api.openai.com/v1/realtime?intent=transcription",
    val openaiModel: String = "gpt-4o-transcribe",
    val doubaoEndpoint: String = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async",
    val deepgramEndpoint: String = "wss://api.deepgram.com/v1/listen",
    val pairingToken: String = "",
    val phoneCompanionUrl: String = "",
    val translationBackend: TranslationBackend = TranslationBackend.AUTO,
    val translationEndpoint: String = "http://127.0.0.1:8080/v1/chat/completions",
    val translationModel: String = "HY-MT1.5-1.8B",
    val translationApiKey: String = "",
    val cloudApiKey: String = "",
    val cloudAppKey: String = "",
)

enum class ExportFormat(val extension: String, val mimeType: String, val label: String) {
    SRT("srt", "application/x-subrip", "SRT"),
    VTT("vtt", "text/vtt", "WebVTT"),
    MARKDOWN("md", "text/markdown", "Markdown"),
    // T17 — screenplay / 台词本 plain-text script with speaker blocks, translations and event tags.
    SCREENPLAY("txt", "text/plain", "Script"),
}

enum class VoiceprintStage {
    IDLE,
    RECORDING,
    ENROLLED,
}

data class VoiceprintOnboardingState(
    val open: Boolean = false,
    val stage: VoiceprintStage = VoiceprintStage.IDLE,
    val elapsedMs: Long = 0L,
    val targetDurationMs: Long = 2500L,
    val voicedDurationMs: Long = 0L,
    val targetVoicedDurationMs: Long = 2500L,
    val vadActive: Boolean = false,
    val currentRms: Float = 0f,
    val waveformSamples: List<Float> = emptyList(),
    val enrolledConfidence: Float = 0f,
    val embeddingDim: Int = 192,
    val errorMessage: String? = null,
) {
    val progressFraction: Float
        get() = (voicedDurationMs.toFloat() / targetVoicedDurationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
}

data class ProviderModalState(
    val open: Boolean = false,
    val draftDaemonUrl: String = "http://127.0.0.1:9488",
    val draftProvider: ProviderKind = ProviderKind.ON_DEVICE_SHERPA,
    val draftAudioSourceMode: AudioSourceMode = AudioSourceMode.UNPROCESSED,
    val draftAutoRouteComputeTier: Boolean = true,
    val draftTargetLang: String = "en",
    val draftBilingual: Boolean = true,
    val draftStereoSplit: Boolean = false,
    val draftPairingToken: String = "",
    val draftPairingCode: String = "",
    val draftPhoneCompanionUrl: String = "",
    val draftTranslationBackend: TranslationBackend = TranslationBackend.AUTO,
    val draftTranslationEndpoint: String = "http://127.0.0.1:8080/v1/chat/completions",
    val draftTranslationModel: String = "HY-MT1.5-1.8B",
    val draftTranslationApiKey: String = "",
    val draftCloudApiKey: String = "",
    val draftCloudAppKey: String = "",
    val validationError: String? = null,
)
