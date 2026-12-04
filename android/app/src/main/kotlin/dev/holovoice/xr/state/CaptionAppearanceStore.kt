package dev.holovoice.xr.state

import android.content.Context
import dev.holovoice.xr.ui.CaptionAppearanceCodec
import dev.holovoice.xr.ui.CaptionAppearanceSettings

/**
 * Persists T11 caption appearance settings in app-private SharedPreferences as a single
 * versioned string encoded by [CaptionAppearanceCodec] (pure, unit-tested). No personal data.
 */
class CaptionAppearanceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): CaptionAppearanceSettings = CaptionAppearanceCodec.decode(prefs.getString(KEY_APPEARANCE, null))

    fun save(settings: CaptionAppearanceSettings) {
        prefs.edit().putString(KEY_APPEARANCE, CaptionAppearanceCodec.encode(settings.clamped())).apply()
    }

    companion object {
        private const val PREFS_NAME = "holovoice_caption_appearance"
        private const val KEY_APPEARANCE = "settings_v1"
    }
}
