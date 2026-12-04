package dev.holovoice.xr.asr

/**
 * Normalization for the special tags emitted by SenseVoiceSmall
 * (`<|zh|>` language, `<|HAPPY|>` emotion, `<|Laughter|>` / `<|Applause|>` / `<|BGM|>` event).
 *
 * In sherpa-onnx v2.0.3 the JNI result exposes the raw tag symbols separately as
 * `OfflineRecognizerResult.lang/emotion/event` (parsed from the first three output tokens);
 * this object turns them into stable, wire-friendly lowercase ids and can also recover tags
 * embedded in raw text for defensive parsing. All functions are pure and JVM-testable.
 */
object SenseVoiceTags {

    private val TAG_REGEX = Regex("<\\|([^|]+)\\|>")

    /** Stable non-speech event ids used by the caption protocol/UI (partition A renders them). */
    const val EVENT_LAUGHTER = "laughter"
    const val EVENT_APPLAUSE = "applause"
    const val EVENT_MUSIC = "music"
    const val EVENT_COUGH = "cough"
    const val EVENT_CRY = "cry"
    const val EVENT_BREATH = "breath"
    const val EVENT_OTHER = "other"

    /** Strips the `<|...|>` wrapper and lower-cases the inner tag; blank input -> "". */
    fun normalizeTag(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim()
            .removePrefix("<|")
            .removeSuffix("|>")
            .trim()
            .lowercase()
    }

    /** Emotion ids emitted by this SenseVoiceSmall checkpoint (tokens.txt special tags). */
    private val KNOWN_EMOTIONS = setOf(
        "happy", "sad", "angry", "disgusted", "fearful", "surprised",
    )

    /**
     * Maps a SenseVoice emotion tag to a stable id. Only the model's known emotion vocabulary
     * is accepted; `NEUTRAL`/`EMO_UNKNOWN`, language tags and blank input return null so the
     * caption UI only shows a badge for a real expressed emotion.
     */
    fun normalizeEmotion(raw: String?): String? {
        val tag = normalizeTag(raw)
        return tag.takeIf { it in KNOWN_EMOTIONS }
    }

    /**
     * Maps a SenseVoice audio-event tag to a stable event id. `Speech` (the default content
     * event), language/control tags and unknown markers return null because they are not
     * non-speech event badges.
     */
    fun normalizeEvent(raw: String?): String? {
        return when (normalizeTag(raw)) {
            "laughter" -> EVENT_LAUGHTER
            "applause" -> EVENT_APPLAUSE
            "bgm", "music" -> EVENT_MUSIC
            "cough" -> EVENT_COUGH
            "cry" -> EVENT_CRY
            "breath" -> EVENT_BREATH
            "aed" -> "audio_event"
            "event_unk", "other" -> EVENT_OTHER
            else -> null
        }
    }

    data class EmbeddedTags(
        val cleanedText: String,
        val emotion: String?,
        val events: List<String>,
    )

    /**
     * Extracts emotion/event tags that may be embedded in raw recognition text and returns the
     * tag-free text. Structured `res.emotion`/`res.event` are preferred by the engine; this is
     * the defensive fallback for builds or paths that only expose the tagged string.
     */
    fun extractFromText(raw: String?): EmbeddedTags {
        if (raw.isNullOrBlank()) return EmbeddedTags("", null, emptyList())
        var emotion: String? = null
        val events = LinkedHashSet<String>()
        TAG_REGEX.findAll(raw).forEach { match ->
            val inner = match.groupValues[1].trim()
            val wrapped = "<|$inner|>"
            normalizeEmotion(wrapped)?.let { if (emotion == null) emotion = it }
            normalizeEvent(wrapped)?.let { events.add(it) }
        }
        val cleaned = raw.replace(TAG_REGEX, "")
            .replace("▁", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return EmbeddedTags(cleanedText = cleaned, emotion = emotion, events = events.toList())
    }
}
