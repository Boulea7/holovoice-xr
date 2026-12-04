package dev.holovoice.xr.ui

import androidx.compose.ui.graphics.Color
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.state.HoloVoiceUiState
import java.util.Locale

/**
 * T11 — user-facing caption appearance and accessibility settings.
 *
 * All values are clamped at the model boundary so persisted/imported values can never produce
 * unreadable text or transparent surfaces. The pure mapping functions below are unit-tested;
 * the Compose views apply them to the galgame frame and the spatial anchored cards.
 */
data class CaptionAppearanceSettings(
    /** Multiplier on the base caption font sizes (slider 0.85..1.45). */
    val fontScale: Float = 1f,
    /** Card/frame surface alpha (slider 0.55..1.0; "background density"). */
    val backgroundOpacity: Float = 0.94f,
    /** Extra line-leading multiplier (slider 0.9..1.5). */
    val lineSpacingScale: Float = 1f,
    /** High-contrast mode: near-black text and near-opaque surfaces. */
    val highContrast: Boolean = false,
    /** Reduce motion: skip the character typewriter reveal. */
    val reduceMotion: Boolean = false,
    /** Color-blind-safe speaker color preset (Okabe-Ito derived). */
    val colorBlindPalette: Boolean = false,
) {
    fun clamped(): CaptionAppearanceSettings = copy(
        fontScale = fontScale.coerceIn(FONT_SCALE_MIN, FONT_SCALE_MAX),
        backgroundOpacity = backgroundOpacity.coerceIn(BG_OPACITY_MIN, BG_OPACITY_MAX),
        lineSpacingScale = lineSpacingScale.coerceIn(LINE_SPACING_MIN, LINE_SPACING_MAX),
    )

    companion object {
        const val FONT_SCALE_MIN = 0.85f
        const val FONT_SCALE_MAX = 1.45f
        const val BG_OPACITY_MIN = 0.55f
        const val BG_OPACITY_MAX = 1f
        const val LINE_SPACING_MIN = 0.9f
        const val LINE_SPACING_MAX = 1.5f
    }
}

/**
 * Tiny deterministic string codec for [CaptionAppearanceSettings] so persistence round-trips
 * are testable without Android SharedPreferences. Forward-compatible: unknown keys are ignored
 * and missing/invalid values fall back to defaults, then everything is clamped.
 */
object CaptionAppearanceCodec {
    fun encode(settings: CaptionAppearanceSettings): String {
        val s = settings.clamped()
        return listOf(
            "v=1",
            "fs=${fmt(s.fontScale)}",
            "bo=${fmt(s.backgroundOpacity)}",
            "ls=${fmt(s.lineSpacingScale)}",
            "hc=${if (s.highContrast) 1 else 0}",
            "rm=${if (s.reduceMotion) 1 else 0}",
            "cb=${if (s.colorBlindPalette) 1 else 0}",
        ).joinToString(";")
    }

    fun decode(raw: String?): CaptionAppearanceSettings {
        if (raw.isNullOrBlank()) return CaptionAppearanceSettings()
        val values = HashMap<String, String>()
        raw.split(';').forEach { part ->
            val eq = part.indexOf('=')
            if (eq > 0) values[part.substring(0, eq).trim()] = part.substring(eq + 1).trim()
        }
        fun float(key: String, default: Float): Float =
            values[key]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default
        fun bool(key: String): Boolean = values[key] == "1"
        return CaptionAppearanceSettings(
            fontScale = float("fs", 1f),
            backgroundOpacity = float("bo", 0.94f),
            lineSpacingScale = float("ls", 1f),
            highContrast = bool("hc"),
            reduceMotion = bool("rm"),
            colorBlindPalette = bool("cb"),
        ).clamped()
    }

    private fun fmt(value: Float): String = String.format(Locale.US, "%.3f", value)
}

/** Font size in sp for a base token size, scaled and clamped to a readable range. */
fun CaptionAppearanceSettings.captionFontSizeSp(baseSp: Float): Float =
    (baseSp * fontScale).coerceIn(13f, 38f)

/** Line height in sp for a base token line height, scaled by font and line-spacing sliders. */
fun CaptionAppearanceSettings.captionLineHeightSp(baseLineSp: Float): Float =
    (baseLineSp * fontScale * lineSpacingScale).coerceIn(16f, 60f)

/** Surface color with the user's background density; high contrast forces near-opaque glass. */
fun CaptionAppearanceSettings.surfaceColor(base: Color): Color =
    base.copy(alpha = if (highContrast) maxOf(backgroundOpacity, 0.98f) else backgroundOpacity)

/** Primary caption text color; high contrast moves to near-black for maximum readability. */
fun CaptionAppearanceSettings.primaryTextColor(base: Color = HoloVoiceTokens.TextPrimary): Color =
    if (highContrast) Color(0xFF0B0F12) else base

/**
 * Speaker color presets. The default palette is the existing deterministic canonical palette;
 * the color-blind preset follows the Okabe-Ito color-vision-deficiency-safe set (yellow is
 * later darkened by [HoloVoiceTokens.parseSpeakerColor] for legibility on the light surface).
 */
object SpeakerColorPresets {
    val COLOR_BLIND_SAFE_PALETTE: List<String> = listOf(
        "#0072B2", // blue
        "#E69F00", // orange
        "#009E73", // bluish green
        "#CC79A7", // reddish purple
        "#56B4E9", // sky blue
        "#D55E00", // vermillion
        "#F0E442", // yellow
        "#4B5367", // slate
    )

    fun hexForIndex(index: Int, colorBlind: Boolean): String {
        val palette = if (colorBlind) COLOR_BLIND_SAFE_PALETTE else SpeakerClusteringEngine.CANONICAL_PALETTE
        val safe = ((index % palette.size) + palette.size) % palette.size
        return palette[safe]
    }
}

/**
 * Resolves the display hex for a speaker under the active appearance settings. When the
 * color-blind preset is on, the speaker's stable index among active interlocutors selects a
 * Okabe-Ito-safe color; otherwise the speaker's stored (clustering-assigned) color is used.
 */
fun speakerDisplayHex(
    state: HoloVoiceUiState,
    speakerId: String,
    storedHex: String,
    appearance: CaptionAppearanceSettings,
): String {
    if (!appearance.colorBlindPalette) return storedHex
    val index = state.activeInterlocutors.indexOfFirst { it.id == speakerId }
    return SpeakerColorPresets.hexForIndex(if (index < 0) 0 else index, colorBlind = true)
}
