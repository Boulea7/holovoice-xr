package dev.holovoice.xr.protocol

import dev.holovoice.xr.asr.SenseVoiceTags
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderReadiness
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import dev.holovoice.xr.model.TranslationBackend
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Tolerant JSON codec aligned 1:1 with the v2 `holovoice-daemon` (:9488) wire contract.
 * Accepts both flat and `payload`-wrapped envelopes, snake_case & camelCase aliases,
 * unified 192-dim CAM++ enrollment, Bearer pairing, Phone Companion streams, and translator config.
 */
object HoloVoiceProtocol {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class LocalWorkerHealth(
        val url: String = "",
        val connected: Boolean = false,
        val backend: String = "",
        val neuralSpeakerEmbedder: Boolean = false,
        val embeddingDim: Int = 192,
        val setupGuide: String? = null,
    )

    data class DaemonHealth(
        val ok: Boolean,
        val version: String,
        val provider: ProviderKind,
        val running: Boolean,
        val sampleRateHz: Int,
        val wsPath: String,
        val companionWsPath: String,
        val ssePath: String,
        val speakersCount: Int,
        val readiness: ProviderReadiness,
        val localWorker: LocalWorkerHealth = LocalWorkerHealth(),
        val authMode: String = "lan",
        val lanBearerRequired: Boolean = true,
        val loopbackTrusted: Boolean = true,
        val mdnsEnabled: Boolean = false,
    )

    sealed interface ServerEvent {
        data class Snapshot(
            val tsMs: Long,
            val provider: ProviderKind,
            val speakers: List<SpeakerProfile>,
            val segments: List<CaptionSegment>,
        ) : ServerEvent

        data class CaptionUpdate(
            val tsMs: Long,
            val segment: CaptionSegment,
        ) : ServerEvent

        data class SpeakerUpdated(
            val tsMs: Long,
            val speaker: SpeakerProfile,
        ) : ServerEvent

        data class ProviderStatus(
            val tsMs: Long,
            val provider: ProviderKind,
            val status: String,
            val message: String?,
        ) : ServerEvent

        data class ErrorEvent(
            val tsMs: Long,
            val message: String,
        ) : ServerEvent

        data class Pong(val tsMs: Long) : ServerEvent

        data class Unknown(val rawType: String) : ServerEvent
    }

    fun parseServerEvent(rawJson: String): ServerEvent? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val type = root.str("type")?.lowercase() ?: return null
        val tsMs = root.lng("ts_ms", "tsMs", "timestamp_ms") ?: 0L
        val body = root["payload"] as? JsonObject ?: root

        return when (type) {
            "snapshot" -> {
                val provider = ProviderKind.fromWire(body.str("provider") ?: root.str("provider"))
                val speakers = (body["speakers"] as? JsonArray)?.mapNotNull { parseSpeaker(it) }.orEmpty()
                val segments = (body["segments"] as? JsonArray)?.mapNotNull { parseSegment(it) }.orEmpty()
                ServerEvent.Snapshot(tsMs, provider, speakers, segments)
            }

            "caption.partial", "partial", "caption.final", "final" -> {
                val forceFinal = type == "caption.final" || type == "final"
                val segObj = body["segment"] as? JsonObject ?: body
                val parsed = parseSegment(segObj, forceFinalOverride = forceFinal) ?: return null
                ServerEvent.CaptionUpdate(tsMs, parsed)
            }

            "speaker.updated", "speaker_updated" -> {
                val spkObj = body["speaker"] as? JsonObject ?: body
                val speaker = parseSpeaker(spkObj) ?: return null
                ServerEvent.SpeakerUpdated(tsMs, speaker)
            }

            "provider.status", "provider_status" -> {
                val provider = ProviderKind.fromWire(body.str("provider"))
                val status = body.str("status") ?: "connected"
                val message = body.str("message")
                ServerEvent.ProviderStatus(tsMs, provider, status, message)
            }

            "error" -> ServerEvent.ErrorEvent(tsMs, body.str("message", "error") ?: "Daemon error")

            "pong" -> ServerEvent.Pong(tsMs)

            else -> ServerEvent.Unknown(type)
        }
    }

    fun parseHealth(rawJson: String): DaemonHealth? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val readyObj = (root["providers_ready"] ?: root["providers_available"] ?: root["providersReady"]) as? JsonObject
        val workerObj = root["local_worker"] as? JsonObject
        val transObj = root["translator"] as? JsonObject
        val authObj = root["auth"] as? JsonObject
        val mdnsObj = root["mdns"] as? JsonObject

        val localWorker = LocalWorkerHealth(
            url = workerObj?.str("url").orEmpty(),
            connected = workerObj?.bool("connected") ?: false,
            backend = workerObj?.str("backend").orEmpty(),
            neuralSpeakerEmbedder = workerObj?.bool("neural_speaker_embedder") ?: false,
            embeddingDim = (workerObj?.lng("embedding_dim") ?: 192L).toInt(),
            setupGuide = workerObj?.str("setup_guide"),
        )

        val readiness = ProviderReadiness(
            onDevice = false,
            local = readyObj?.bool("local") ?: localWorker.connected,
            openai = readyObj?.bool("openai") ?: false,
            doubao = readyObj?.bool("doubao") ?: false,
            deepgram = readyObj?.bool("deepgram") ?: false,
            translatorReady = transObj?.bool("ready") ?: false,
            translatorProvider = transObj?.str("provider") ?: "none",
            localSetupGuide = localWorker.setupGuide,
        )

        return DaemonHealth(
            ok = root.bool("ok") ?: true,
            version = root.str("version") ?: "0.2.0",
            provider = ProviderKind.fromWire(root.str("provider") ?: "local"),
            running = root.bool("running") ?: true,
            sampleRateHz = (root.lng("sample_rate_hz", "sampleRateHz") ?: 16000L).toInt(),
            wsPath = root.str("ws_path", "wsPath") ?: "/ws/captions",
            companionWsPath = root.str("companion_ws_path", "companionWsPath") ?: "/ws/companion",
            ssePath = root.str("sse_path", "ssePath") ?: "/api/v1/events",
            speakersCount = (root.lng("speakers_count", "speakersCount") ?: 0L).toInt(),
            readiness = readiness,
            localWorker = localWorker,
            authMode = authObj?.str("mode") ?: "lan",
            lanBearerRequired = authObj?.bool("lan_bearer_required") ?: true,
            loopbackTrusted = authObj?.bool("loopback_trusted") ?: true,
            mdnsEnabled = mdnsObj?.bool("enabled") ?: false,
        )
    }

    fun parsePairingClaimResponse(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        return root.str("bearer_token", "bearerToken", "token")
    }

    fun parseSpeakersResponse(rawJson: String): List<SpeakerProfile> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root["speakers"] as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return array.mapNotNull { parseSpeaker(it) }
    }

    fun parseSpeaker(element: JsonElement): SpeakerProfile? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id", "speaker_id", "speakerId") ?: return null
        val name = obj.str("name", "speaker_name", "speakerName") ?: id
        val isSelf = obj.bool("is_self", "isSelf") ?: false
        val role = SpeakerRole.fromWire(obj.str("role"), isSelf)
        val colorHex = obj.str("color_hex", "colorHex") ?: if (role == SpeakerRole.SELF) "#38BDF8" else "#A78BFA"
        val anchorObj = obj["anchor"] as? JsonObject
        val anchor = parseAnchor(anchorObj) ?: SpatialAnchor3D()
        val embedding = (obj["embedding"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull }
            .orEmpty()
        return SpeakerProfile(
            id = id,
            name = name,
            role = role,
            colorHex = colorHex,
            enrolled = obj.bool("enrolled") ?: false,
            confidence = obj.flt("confidence") ?: 0.9f,
            anchor = anchor,
            active = obj.bool("active") ?: false,
            lastSpokeMs = obj.lng("last_spoke_ms", "lastSpokeMs") ?: 0L,
            voiceprintVector = embedding,
        )
    }

    fun parseSegment(element: JsonElement, forceFinalOverride: Boolean? = null): CaptionSegment? {
        val obj = element as? JsonObject ?: return null
        val text = obj.str("text") ?: return null
        val utteranceId = obj.str("utterance_id", "utteranceId", "id") ?: "utt-${text.hashCode()}"
        val id = obj.str("id") ?: utteranceId
        val speakerId = obj.str("speaker_id", "speakerId") ?: "speaker-1"
        val speakerName = obj.str("speaker_name", "speakerName")
            ?: if (speakerId.equals("me", ignoreCase = true)) "Me" else speakerId
        val isSelf = obj.bool("is_self", "isSelf") ?: speakerId.equals("me", ignoreCase = true)
        val isFinal = forceFinalOverride ?: obj.bool("is_final", "isFinal", "definite") ?: false
        val anchor = parseAnchor(obj["anchor"] as? JsonObject)
        val sourceRole = obj.str("source_role", "sourceRole")
        val computeTier = ComputeTier.fromWire(obj.str("compute_tier", "computeTier"))
            ?: if (sourceRole == "interlocutor_mic") ComputeTier.PHONE_COMPANION else ComputeTier.MAC_LAN

        return CaptionSegment(
            id = id,
            utteranceId = utteranceId,
            speakerId = speakerId,
            speakerName = speakerName,
            isSelf = isSelf,
            text = text,
            translation = obj.str("translation"),
            lang = obj.str("lang", "language") ?: "zh",
            targetLang = obj.str("target_lang", "targetLang"),
            isFinal = isFinal,
            confidence = obj.flt("confidence") ?: 0.92f,
            emotion = obj.str("emotion"),
            events = parseEvents(obj),
            startMs = obj.lng("start_ms", "startMs") ?: 0L,
            endMs = obj.lng("end_ms", "endMs") ?: 0L,
            anchor = anchor,
            computeTier = computeTier,
            sourceRole = sourceRole,
        )
    }

    /**
     * Parses the T24/C-T24 non-speech event vocabulary from a segment payload:
     * `events` as a JSON string array (preferred), a single `events` string, or the
     * legacy single `event` field. Stable wire ids pass through; raw SenseVoice tag
     * forms (`<|Laughter|>`, `bgm`, `aed`, ...) are normalized via [SenseVoiceTags].
     * Duplicates are removed and order is preserved.
     */
    fun parseEvents(obj: JsonObject): List<String> {
        val raw = mutableListOf<String>()
        when (val events = obj["events"]) {
            is JsonArray -> events.forEach { element ->
                (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let(raw::add)
            }
            is JsonPrimitive -> events.contentOrNull?.takeIf { it.isNotBlank() }?.let(raw::add)
            else -> Unit
        }
        obj.str("event")?.takeIf { it.isNotBlank() }?.let(raw::add)

        val stable = LinkedHashSet<String>()
        raw.forEach { value ->
            val trimmed = value.trim()
            if (trimmed in STABLE_EVENT_IDS) {
                stable.add(trimmed)
            } else {
                SenseVoiceTags.normalizeEvent(trimmed)?.let(stable::add)
            }
        }
        return stable.toList()
    }

    private val STABLE_EVENT_IDS: Set<String> = setOf(
        SenseVoiceTags.EVENT_LAUGHTER,
        SenseVoiceTags.EVENT_APPLAUSE,
        SenseVoiceTags.EVENT_MUSIC,
        SenseVoiceTags.EVENT_COUGH,
        SenseVoiceTags.EVENT_CRY,
        SenseVoiceTags.EVENT_BREATH,
        "audio_event",
        SenseVoiceTags.EVENT_OTHER,
    )

    private fun parseAnchor(obj: JsonObject?): SpatialAnchor3D? {
        if (obj == null) return null
        return SpatialAnchor3D(
            azimuthDeg = obj.flt("azimuth_deg", "azimuthDeg") ?: 0f,
            elevationDeg = obj.flt("elevation_deg", "elevationDeg") ?: -5f,
            distanceM = obj.flt("distance_m", "distanceM") ?: 1.65f,
            pinned = obj.bool("pinned") ?: false,
            x = obj.flt("x") ?: 0f,
            y = obj.flt("y") ?: -0.35f,
            z = obj.flt("z") ?: -1.65f,
            worldAnchorUuid = obj.str("world_anchor_uuid", "worldAnchorUuid"),
            anchorSource = obj.str("anchor_source", "anchorSource") ?: "daemon",
            faceTrackId = obj.str("face_track_id", "faceTrackId"),
        )
    }

    // ---- Client Frame Encoders ----

    fun encodeAudioChunk(
        pcmBase64: String,
        sampleRateHz: Int = 16000,
        channelHint: String? = null,
        sourceRole: String? = null,
        speakerId: String? = null,
        speakerName: String? = null,
    ): String = buildJsonObject {
        put("type", "audio.chunk")
        put("pcm_b64", pcmBase64)
        put("sample_rate_hz", sampleRateHz)
        if (!channelHint.isNullOrBlank()) put("channel_hint", channelHint)
        if (!sourceRole.isNullOrBlank()) put("source_role", sourceRole)
        if (!speakerId.isNullOrBlank()) put("speaker_id", speakerId)
        if (!speakerName.isNullOrBlank()) put("speaker_name", speakerName)
    }.toString()

    fun encodeSessionHello(
        sourceRole: String = "wearer_mic",
        channels: Int = 1,
        sampleRateHz: Int = 16000,
    ): String = buildJsonObject {
        put("type", "session.hello")
        put("source_role", sourceRole)
        put("channels", channels)
        put("sample_rate_hz", sampleRateHz)
    }.toString()

    fun encodeProviderSelect(
        provider: ProviderKind,
        targetLang: String,
        bilingual: Boolean,
    ): String = buildJsonObject {
        put("type", "provider.select")
        put("provider", provider.wireId)
        put("target_lang", targetLang)
        put("bilingual", bilingual)
    }.toString()

    fun encodeSpeakerAnchor(speakerId: String, anchor: SpatialAnchor3D): String = buildJsonObject {
        put("type", "speaker.anchor")
        put("speaker_id", speakerId)
        put("azimuth_deg", anchor.azimuthDeg)
        put("elevation_deg", anchor.elevationDeg)
        put("distance_m", anchor.distanceM)
        put("pinned", anchor.pinned)
        put("x", anchor.x)
        put("y", anchor.y)
        put("z", anchor.z)
        anchor.worldAnchorUuid?.let { put("world_anchor_uuid", it) }
        put("anchor_source", anchor.anchorSource)
    }.toString()

    fun encodeSpeakerRename(speakerId: String, newName: String): String = buildJsonObject {
        put("type", "speaker.rename")
        put("speaker_id", speakerId)
        put("name", newName)
    }.toString()

    fun encodeSpeakerMerge(sourceId: String, targetId: String): String = buildJsonObject {
        put("type", "speaker.merge")
        put("source_id", sourceId)
        put("target_id", targetId)
    }.toString()

    fun encodeEnrollRequest(
        speakerId: String,
        name: String,
        durationMs: Long,
        pcmBase64: String? = null,
        embedding: List<Float> = emptyList(),
        sampleRateHz: Int = 16000,
    ): String = buildJsonObject {
        put("speaker_id", speakerId)
        put("name", name)
        put("role", if (speakerId == "me") "self" else "interlocutor")
        put("duration_ms", durationMs)
        put("sample_rate_hz", sampleRateHz)
        if (!pcmBase64.isNullOrEmpty()) {
            put("pcm_b64", pcmBase64)
        }
        if (embedding.isNotEmpty()) {
            put("embedding", buildJsonArray { embedding.forEach { add(it) } })
        }
    }.toString()

    fun encodeConfigPatch(
        provider: ProviderKind,
        targetLang: String,
        bilingual: Boolean,
        translationBackend: TranslationBackend? = null,
        translationEndpoint: String? = null,
        translationModel: String? = null,
    ): String = buildJsonObject {
        put("provider", provider.wireId)
        put("target_lang", targetLang)
        put("bilingual", bilingual)
        if (translationBackend != null) {
            val daemonTranslator = when (translationBackend) {
                TranslationBackend.LOCAL_LLM -> "local"
                TranslationBackend.CUSTOM -> "local"
                else -> translationBackend.wireId
            }
            put("translator", daemonTranslator)
        }
        if (!translationEndpoint.isNullOrBlank()) {
            put("translate_url", translationEndpoint.trim())
        }
        if (!translationModel.isNullOrBlank()) {
            put("translate_model", translationModel.trim())
        }
    }.toString()

    fun encodePairClaimRequest(code: String): String = buildJsonObject {
        put("code", code.trim())
    }.toString()

    fun encodePing(): String = """{"type":"ping"}"""

    private fun JsonObject.str(vararg keys: String): String? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.contentOrNull
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun JsonObject.bool(vararg keys: String): Boolean? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.booleanOrNull
            if (v != null) return v
        }
        return null
    }

    private fun JsonObject.flt(vararg keys: String): Float? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.floatOrNull
            if (v != null) return v
        }
        return null
    }

    private fun JsonObject.lng(vararg keys: String): Long? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.longOrNull
            if (v != null) return v
        }
        return null
    }
}
