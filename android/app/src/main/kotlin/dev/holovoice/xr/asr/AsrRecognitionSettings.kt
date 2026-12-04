package dev.holovoice.xr.asr

import java.io.File

/**
 * Explicit recognition language choice for the on-device pipeline (T24).
 *
 * `AUTO` keeps the historical behaviour: the streaming X-ASR pass handles zh/en and the
 * SenseVoice 2nd pass runs with `language = "auto"` and reports its own LangID. Forced
 * languages map to the tags accepted by `OfflineSenseVoiceModelConfig.language`
 * (`zh`, `en`, `ja`, `ko`, `yue`; see the model's `lang2id` table).
 */
enum class AsrLanguage(
    val wireId: String,
    val senseVoiceTag: String,
    val labelZh: String,
    val labelEn: String,
) {
    AUTO("auto", "auto", "自动检测", "Auto detect"),
    ZH("zh", "zh", "中文（普通话）", "Chinese (Mandarin)"),
    EN("en", "en", "English", "English"),
    JA("ja", "ja", "日本語", "Japanese"),
    KO("ko", "ko", "한국어", "Korean"),
    YUE("yue", "yue", "粤语", "Cantonese");

    companion object {
        fun fromWire(value: String?): AsrLanguage =
            entries.firstOrNull { it.wireId.equals(value?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * User-tunable on-device ASR options. All fields are plain data so the controller/UI layer
 * (partition A, T17) can persist and observe them without touching the native engine.
 *
 * @param language explicit recognition language; [AsrLanguage.AUTO] uses model LangID.
 * @param hotwords terminology/bias phrases written one per line to the sherpa hotwords file
 *   consumed by the streaming transducer (`OnlineRecognizerConfig.hotwordsFile`).
 * @param hotwordScore global boost score for hotword tokens (sherpa default 1.5).
 * @param emitNonSpeechEvents when false, laughter/applause/music/... tags are parsed but
 *   not attached to [OnDeviceSpeechEngine.FinalRecognition.events].
 */
data class AsrRecognitionSettings(
    val language: AsrLanguage = AsrLanguage.AUTO,
    val hotwords: List<String> = emptyList(),
    val hotwordScore: Float = DEFAULT_HOTWORD_SCORE,
    val emitNonSpeechEvents: Boolean = true,
) {
    /** Trimmed, de-duplicated, bounded hotword terms in stable order. */
    fun normalizedHotwords(): List<String> {
        val seen = LinkedHashSet<String>()
        for (raw in hotwords) {
            val term = raw.trim().replace(Regex("\\s+"), " ")
            if (term.isEmpty() || term.length > MAX_TERM_LENGTH) continue
            seen.add(term)
            if (seen.size >= MAX_TERMS) break
        }
        return seen.toList()
    }

    val normalizedHotwordScore: Float
        get() = hotwordScore.coerceIn(MIN_HOTWORD_SCORE, MAX_HOTWORD_SCORE)

    companion object {
        const val DEFAULT_HOTWORD_SCORE = 1.5f
        const val MIN_HOTWORD_SCORE = 0.1f
        const val MAX_HOTWORD_SCORE = 10.0f
        const val MAX_TERMS = 200
        const val MAX_TERM_LENGTH = 64

        fun fromTerms(
            terms: List<String>,
            language: AsrLanguage = AsrLanguage.AUTO,
            hotwordScore: Float = DEFAULT_HOTWORD_SCORE,
            emitNonSpeechEvents: Boolean = true,
        ): AsrRecognitionSettings =
            AsrRecognitionSettings(
                language = language,
                hotwords = terms,
                hotwordScore = hotwordScore,
                emitNonSpeechEvents = emitNonSpeechEvents,
            )
    }
}

/**
 * Pure mapping from [AsrRecognitionSettings] to the sherpa-onnx configuration values.
 * Kept free of JNI/sherpa types so parameter mapping is covered by fast JVM unit tests.
 */
object AsrConfigPlan {

    /** Value for `OfflineSenseVoiceModelConfig.language`. */
    fun senseVoiceLanguageTag(settings: AsrRecognitionSettings): String =
        settings.language.senseVoiceTag

    /**
     * Path for `OnlineRecognizerConfig.hotwordsFile`, or null when there is no usable
     * hotword vocabulary or no writable file was supplied.
     */
    fun hotwordsFilePath(settings: AsrRecognitionSettings, hotwordsFile: File?): String? {
        if (settings.normalizedHotwords().isEmpty()) return null
        return hotwordsFile?.absolutePath
    }

    /** Value for `OnlineRecognizerConfig.hotwordsScore`. */
    fun hotwordsScore(settings: AsrRecognitionSettings): Float = settings.normalizedHotwordScore

    /**
     * Formats the hotwords file content expected by sherpa-onnx: one phrase per line
     * (the upstream example `hotwords_cn.txt` contains a single term per line).
     */
    fun formatHotwordsFileContent(settings: AsrRecognitionSettings): String {
        val terms = settings.normalizedHotwords()
        if (terms.isEmpty()) return ""
        return terms.joinToString(separator = "\n", postfix = "\n")
    }
}
