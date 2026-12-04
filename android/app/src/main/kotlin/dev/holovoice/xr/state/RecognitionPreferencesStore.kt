package dev.holovoice.xr.state

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * T17 — user recognition preferences for the on-device ASR pipeline: explicit language
 * (`dev.holovoice.xr.asr.AsrLanguage.wireId`, `auto` by default) and the bounded hotword /
 * terminology vocabulary. The engine-side mapping and normalization live in partition C's
 * `AsrRecognitionSettings` (T24); this A-owned store only persists the user choices.
 */
@Serializable
data class RecognitionPreferences(
    val languageWire: String = "auto",
    val hotwords: List<String> = emptyList(),
)

/**
 * Versioned SharedPreferences store for [RecognitionPreferences]. The hotword list is normalized
 * by `AsrRecognitionSettings.normalizedHotwords()` before being saved (trim/dedupe/bounds).
 */
class RecognitionPreferencesStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): RecognitionPreferences = runCatching {
        prefs.getString(KEY_SETTINGS, null)?.let { json.decodeFromString<RecognitionPreferences>(it) }
    }.getOrNull() ?: RecognitionPreferences()

    fun save(preferences: RecognitionPreferences) {
        prefs.edit().putString(KEY_SETTINGS, json.encodeToString(preferences)).apply()
    }

    companion object {
        const val PREFS_NAME = "holovoice_recognition"
        const val KEY_SETTINGS = "settings_v1"
        const val HOTWORDS_FILE_NAME = "holovoice_hotwords.txt"
    }
}
