package dev.holovoice.xr

import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.state.HoloVoiceUiState
import dev.holovoice.xr.ui.CaptionAppearanceCodec
import dev.holovoice.xr.ui.CaptionAppearanceSettings
import dev.holovoice.xr.ui.CaptionTypewriter
import dev.holovoice.xr.ui.SpeakerColorPresets
import dev.holovoice.xr.ui.captionFontSizeSp
import dev.holovoice.xr.ui.captionLineHeightSp
import dev.holovoice.xr.ui.primaryTextColor
import dev.holovoice.xr.ui.speakerDisplayHex
import dev.holovoice.xr.ui.surfaceColor
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T11 — caption appearance/accessibility settings: persistence codec round-trip and clamping,
 * font/line-height mapping, surface/contrast mapping, color-blind speaker presets and the
 * reduce-motion typewriter shortcut.
 */
class CaptionAppearanceTest {

    @Test
    fun codecRoundTripsAllSettings() {
        val settings = CaptionAppearanceSettings(
            fontScale = 1.3f,
            backgroundOpacity = 0.72f,
            lineSpacingScale = 1.25f,
            highContrast = true,
            reduceMotion = true,
            colorBlindPalette = true,
        )
        val decoded = CaptionAppearanceCodec.decode(CaptionAppearanceCodec.encode(settings))
        assertEquals(1.3f, decoded.fontScale, 1e-3f)
        assertEquals(0.72f, decoded.backgroundOpacity, 1e-3f)
        assertEquals(1.25f, decoded.lineSpacingScale, 1e-3f)
        assertTrue(decoded.highContrast)
        assertTrue(decoded.reduceMotion)
        assertTrue(decoded.colorBlindPalette)
    }

    @Test
    fun codecDefaultsForBlankOrGarbageAndClampsOutOfRange() {
        val defaults = CaptionAppearanceCodec.decode(null)
        assertEquals(CaptionAppearanceSettings(), defaults)
        assertEquals(1f, CaptionAppearanceCodec.decode("").fontScale)

        val garbage = CaptionAppearanceCodec.decode("v=1;fs=9;bo=-2;ls=99;hc=yes;rm=1;cb=0;unknown=x")
        assertEquals(CaptionAppearanceSettings.FONT_SCALE_MAX, garbage.fontScale)
        assertEquals(CaptionAppearanceSettings.BG_OPACITY_MIN, garbage.backgroundOpacity)
        assertEquals(CaptionAppearanceSettings.LINE_SPACING_MAX, garbage.lineSpacingScale)
        // Only the literal "1" enables booleans; "yes" is not truthy.
        assertTrue(garbage.reduceMotion)
        assertTrue(!garbage.highContrast)
        assertTrue(!garbage.colorBlindPalette)
    }

    @Test
    fun clampedModelKeepsSlidersInsideRanges() {
        val clamped = CaptionAppearanceSettings(fontScale = 5f, backgroundOpacity = 0f, lineSpacingScale = 0.1f).clamped()
        assertEquals(CaptionAppearanceSettings.FONT_SCALE_MAX, clamped.fontScale)
        assertEquals(CaptionAppearanceSettings.BG_OPACITY_MIN, clamped.backgroundOpacity)
        assertEquals(CaptionAppearanceSettings.LINE_SPACING_MIN, clamped.lineSpacingScale)
    }

    @Test
    fun fontAndLineHeightMappingScalesAndClamps() {
        val normal = CaptionAppearanceSettings()
        assertEquals(21f, normal.captionFontSizeSp(21f), 0.001f)
        assertEquals(30f, normal.captionLineHeightSp(30f), 0.001f)

        val large = CaptionAppearanceSettings(fontScale = 1.45f, lineSpacingScale = 1.5f)
        assertEquals(30.45f, large.captionFontSizeSp(21f), 0.01f)
        // 30 * 1.45 * 1.5 = 65.25 -> clamped to 60.
        assertEquals(60f, large.captionLineHeightSp(30f), 0.01f)

        val small = CaptionAppearanceSettings(fontScale = 0.85f, lineSpacingScale = 0.9f)
        assertEquals(17.85f, small.captionFontSizeSp(21f), 0.01f)
        assertEquals(22.95f, small.captionLineHeightSp(30f), 0.01f)
    }

    @Test
    fun surfaceOpacityFollowsDensityAndHighContrastForcesOpaque() {
        val base = dev.holovoice.xr.ui.HoloVoiceTokens.GlassSurfaceElevated
        val translucent = CaptionAppearanceSettings(backgroundOpacity = 0.6f)
        assertEquals(0.6f, translucent.surfaceColor(base).alpha, 0.01f)

        val highContrast = CaptionAppearanceSettings(backgroundOpacity = 0.6f, highContrast = true)
        assertTrue(highContrast.surfaceColor(base).alpha >= 0.98f)
        assertEquals(0xFF0B0F12.toInt(), highContrast.primaryTextColor().toArgb())
        // Non-high-contrast keeps the token text color.
        assertEquals(
            dev.holovoice.xr.ui.HoloVoiceTokens.TextPrimary.toArgb(),
            CaptionAppearanceSettings().primaryTextColor().toArgb(),
        )
    }

    @Test
    fun colorBlindPaletteIsDistinctAndWrapsDeterministically() {
        val safe = SpeakerColorPresets.COLOR_BLIND_SAFE_PALETTE
        assertEquals(8, safe.size)
        // Okabe-Ito set is not the canonical violet/mint/rose palette.
        assertNotEquals(dev.holovoice.xr.diarize.SpeakerClusteringEngine.CANONICAL_PALETTE.first(), safe.first())
        assertEquals(safe[0], SpeakerColorPresets.hexForIndex(0, colorBlind = true))
        assertEquals(safe[0], SpeakerColorPresets.hexForIndex(safe.size, colorBlind = true))
        assertEquals(
            dev.holovoice.xr.diarize.SpeakerClusteringEngine.CANONICAL_PALETTE[0],
            SpeakerColorPresets.hexForIndex(0, colorBlind = false),
        )
    }

    @Test
    fun speakerDisplayHexUsesPresetOnlyWhenEnabledAndStableByInterlocutorIndex() {
        val state = HoloVoiceUiState(
            speakers = listOf(
                SpeakerProfile(id = "me", name = "Me", role = dev.holovoice.xr.model.SpeakerRole.SELF),
                SpeakerProfile(id = "s1", name = "A", colorHex = "#A78BFA"),
                SpeakerProfile(id = "s2", name = "B", colorHex = "#34D399"),
            ),
        )
        val normal = CaptionAppearanceSettings()
        assertEquals("#A78BFA", speakerDisplayHex(state, "s1", "#A78BFA", normal))

        val colorBlind = CaptionAppearanceSettings(colorBlindPalette = true)
        assertEquals(SpeakerColorPresets.COLOR_BLIND_SAFE_PALETTE[0], speakerDisplayHex(state, "s1", "#A78BFA", colorBlind))
        assertEquals(SpeakerColorPresets.COLOR_BLIND_SAFE_PALETTE[1], speakerDisplayHex(state, "s2", "#34D399", colorBlind))
        // Unknown speaker id falls back to index 0 of the preset rather than crashing.
        assertEquals(
            SpeakerColorPresets.COLOR_BLIND_SAFE_PALETTE[0],
            speakerDisplayHex(state, "ghost", "#000000", colorBlind),
        )
    }

    @Test
    fun reduceMotionRevealsWholeTypewriterImmediately() {
        val tw = CaptionTypewriter(charsPerTick = 2)
        tw.bind("u1", "减少动效时整句直接显示")
        assertEquals(1, tw.revealedChars)
        val revealed = tw.revealAll()
        assertEquals("减少动效时整句直接显示".length, revealed)
        assertTrue(tw.isFinished)
        assertEquals("减少动效时整句直接显示", tw.displayedText())
    }
}
