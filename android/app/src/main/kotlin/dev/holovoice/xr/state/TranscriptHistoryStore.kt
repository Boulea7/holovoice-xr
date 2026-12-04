package dev.holovoice.xr.state

import android.content.Context
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * T17 — durable on-device transcript history. The in-memory `CaptionStateMachine` keeps at most
 * 360 live segments; this store persists the finalized/retained turns in app-private files so the
 * transcript survives process death (the Android side previously lost history on kill; only the
 * Mac SQLite daemon persisted). 100% local, no network.
 *
 * Restored rows are put in an idempotent `hist:` namespace ([TranscriptHistoryNamespace]) so the
 * engine's per-process utterance counter (which restarts at `ondev-1`) cannot overwrite an old
 * restored row via the state machine's utterance-id upsert.
 */
class TranscriptHistoryStore(private val file: File) {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): List<CaptionSegment> = runCatching {
        if (!file.isFile || !file.canRead()) return emptyList()
        json.decodeFromString<HistoryVault>(file.readText(Charsets.UTF_8)).segments.map { it.toSegment() }
    }.getOrDefault(emptyList())

    fun save(segments: List<CaptionSegment>): Boolean = runCatching {
        val persisted = segments
            .filter { it.isFinal || it.retainedAtStop }
            .takeLast(MAX_PERSISTED)
            .map { PersistedSegment.from(it) }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(HistoryVault(segments = persisted)), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    @Serializable
    private data class HistoryVault(
        val schemaVersion: Int = SCHEMA_VERSION,
        val segments: List<PersistedSegment> = emptyList(),
    )

    @Serializable
    private data class PersistedSegment(
        val id: String,
        val utteranceId: String,
        val speakerId: String,
        val speakerName: String,
        val isSelf: Boolean,
        val text: String,
        val translation: String? = null,
        val lang: String = "zh",
        val targetLang: String? = "en",
        val isFinal: Boolean = true,
        val confidence: Float = 0.94f,
        val emotion: String? = null,
        val events: List<String> = emptyList(),
        val startMs: Long = 0L,
        val endMs: Long = 0L,
        val computeTierWire: String = ComputeTier.ON_DEVICE_OFFLINE.wireId,
        val sourceRole: String? = null,
        val translatedPartial: Boolean = false,
        val retainedAtStop: Boolean = false,
        val edited: Boolean = false,
    ) {
        fun toSegment(): CaptionSegment = CaptionSegment(
            id = id,
            utteranceId = utteranceId,
            speakerId = speakerId,
            speakerName = speakerName,
            isSelf = isSelf,
            text = text,
            translation = translation,
            lang = lang,
            targetLang = targetLang,
            isFinal = isFinal,
            confidence = confidence,
            emotion = emotion,
            events = events,
            startMs = startMs,
            endMs = endMs,
            anchor = null,
            computeTier = ComputeTier.fromWire(computeTierWire) ?: ComputeTier.ON_DEVICE_OFFLINE,
            sourceRole = sourceRole,
            translatedPartial = translatedPartial,
            retainedAtStop = retainedAtStop,
            edited = edited,
        )

        companion object {
            fun from(segment: CaptionSegment): PersistedSegment = PersistedSegment(
                id = segment.id,
                utteranceId = segment.utteranceId,
                speakerId = segment.speakerId,
                speakerName = segment.speakerName,
                isSelf = segment.isSelf,
                text = segment.text,
                translation = segment.translation,
                lang = segment.lang,
                targetLang = segment.targetLang,
                isFinal = segment.isFinal,
                confidence = segment.confidence,
                emotion = segment.emotion,
                events = segment.events,
                startMs = segment.startMs,
                endMs = segment.endMs,
                computeTierWire = segment.computeTier.wireId,
                sourceRole = segment.sourceRole,
                translatedPartial = segment.translatedPartial,
                retainedAtStop = segment.retainedAtStop,
                edited = segment.edited,
            )
        }
    }

    companion object {
        const val FILE_NAME = "holovoice_transcript_history_v1.json"
        const val SCHEMA_VERSION = 1
        const val MAX_PERSISTED = 500
    }
}

/**
 * Idempotent `hist:` namespace for restored history ids. Applied once at process start; already
 * namespaced ids (from a previous restore that was re-persisted) are left untouched.
 */
object TranscriptHistoryNamespace {
    const val PREFIX = "hist:"

    fun rewriteId(id: String): String = if (id.startsWith(PREFIX)) id else "$PREFIX$id"

    fun restore(segments: List<CaptionSegment>): List<CaptionSegment> = segments.map { seg ->
        val newId = rewriteId(seg.id)
        val newUtterance = rewriteId(seg.utteranceId)
        if (newId == seg.id && newUtterance == seg.utteranceId) seg
        else seg.copy(id = newId, utteranceId = newUtterance)
    }
}
