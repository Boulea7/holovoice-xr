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
 * Supported ASR / realtime transcription backends.
 * Credentials are strictly supplied through daemon environment variables or local user pairing — never hardcoded.
 */
enum class ProviderKind(
    val wireId: String,
    val displayName: String,
    val endpointHint: String,
    val protocolNote: String,
) {
    DEMO(
        wireId = "demo",
        displayName = "Demo Simulator",
        endpointHint = "offline://loopback-multilingual",
        protocolNote = "Zero-key EN/ZH/JA 4-speaker live spatial stream",
    ),
    OPENAI_REALTIME(
        wireId = "openai",
        displayName = "OpenAI GPT Realtime",
        endpointHint = "wss://api.openai.com/v1/realtime?intent=transcription",
        protocolNote = "GA Realtime WS (model in session.update, PCM16 24kHz, speaches compatible)",
    ),
    DOUBAO_REALTIME(
        wireId = "doubao",
        displayName = "Doubao Real-Time",
        endpointHint = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async",
        protocolNote = "Volcengine SAUC v3 (volc.seedasr.sauc.duration, PCM16 16kHz, definite lock)",
    ),
    LOCAL_SHERPA_ONNX(
        wireId = "local",
        displayName = "Local sherpa-onnx",
        endpointHint = "http://127.0.0.1:9488/ws/captions",
        protocolNote = "Silero VAD v5 + SenseVoiceSmall/Paraformer + CAM++ (>=v1.12.10 16KB aligned)",
    );

    companion object {
        fun fromWire(value: String?): ProviderKind = when (value?.trim()?.lowercase()) {
            "openai", "openai_realtime", "gpt", "gpt_realtime" -> OPENAI_REALTIME
            "doubao", "doubao_realtime", "volcengine", "sauc" -> DOUBAO_REALTIME
            "local", "local_sherpa_onnx", "sherpa", "sherpa-onnx", "whisper" -> LOCAL_SHERPA_ONNX
            else -> DEMO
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
 * 3D room anchor positioned cleanly beneath an active speaker (chin/chest offset y - 0.35m).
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
    val lang: String = "en",
    val targetLang: String? = "zh",
    val isFinal: Boolean = false,
    val confidence: Float = 0.94f,
    val emotion: String? = null,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val anchor: SpatialAnchor3D? = null,
)

data class QuickReplyChoice(
    val id: String,
    val label: String,
    val replyText: String,
    val translation: String,
    val tone: String = "calm",
)

enum class ConnectionStatus {
    DEMO_LOCAL,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

data class ProviderReadiness(
    val demo: Boolean = true,
    val openai: Boolean = false,
    val doubao: Boolean = false,
    val local: Boolean = false,
)

data class ProviderConfig(
    val daemonUrl: String = "http://127.0.0.1:9488",
    val provider: ProviderKind = ProviderKind.DEMO,
    val targetLang: String = "zh",
    val bilingualEnabled: Boolean = true,
    val dualChannelStereoSplit: Boolean = false,
    val openaiBaseUrl: String = "wss://api.openai.com/v1/realtime?intent=transcription",
    val openaiModel: String = "gpt-4o-transcribe",
    val doubaoEndpoint: String = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async",
    val pairingToken: String = "",
)

enum class ExportFormat(val extension: String, val mimeType: String, val label: String) {
    SRT("srt", "application/x-subrip", "SRT"),
    VTT("vtt", "text/vtt", "WebVTT"),
    MARKDOWN("md", "text/markdown", "Markdown"),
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
    val targetDurationMs: Long = 3000L,
    val currentRms: Float = 0f,
    val waveformSamples: List<Float> = emptyList(),
    val enrolledConfidence: Float = 0f,
    val errorMessage: String? = null,
) {
    val progressFraction: Float
        get() = (elapsedMs.toFloat() / targetDurationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
}

data class ProviderModalState(
    val open: Boolean = false,
    val draftDaemonUrl: String = "http://127.0.0.1:9488",
    val draftProvider: ProviderKind = ProviderKind.DEMO,
    val draftTargetLang: String = "zh",
    val draftBilingual: Boolean = true,
    val draftStereoSplit: Boolean = false,
    val draftPairingToken: String = "",
    val validationError: String? = null,
)
