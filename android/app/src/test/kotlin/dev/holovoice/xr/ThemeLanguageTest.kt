package dev.holovoice.xr

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import dev.holovoice.xr.ui.HoloVoiceTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * T12 — regression guard for the light Cloud Crystal theme language and the removal of the
 * old dark-panel / colored-1px-border language. The visual screenshot walkthrough and the
 * on-headset installed-package check remain part of T06 (real device); these assertions keep
 * the codebase from regressing to pure-black buttons, dark surface tokens or decorative
 * colored hairline borders.
 */
class ThemeLanguageTest {

    @Test
    fun surfaceTokensStayLightAndInkTokensStayDark() {
        val lightSurfaces = listOf(
            HoloVoiceTokens.Window,
            HoloVoiceTokens.GlassSurface,
            HoloVoiceTokens.GlassSurfaceElevated,
            HoloVoiceTokens.GlassModalSurface,
            HoloVoiceTokens.GlassSurfaceSubtle,
            HoloVoiceTokens.GlassGalgameArc,
            HoloVoiceTokens.SelfSkyContainer,
            HoloVoiceTokens.LiveEmeraldContainer,
            HoloVoiceTokens.AttentionAmberContainer,
            HoloVoiceTokens.DangerRoseContainer,
            HoloVoiceTokens.SpeakerVioletContainer,
            HoloVoiceTokens.InputFieldContainer,
            HoloVoiceTokens.QrPaper,
        )
        lightSurfaces.forEach { color ->
            assertTrue("surface token $color must stay light (luminance>0.75)", color.luminance() > 0.75f)
        }

        val darkInk = listOf(
            HoloVoiceTokens.TextPrimary,
            HoloVoiceTokens.TextSecondary,
            HoloVoiceTokens.TextMetadata,
            HoloVoiceTokens.ChipTextLight,
            HoloVoiceTokens.PrimaryCtaContainer,
            HoloVoiceTokens.SelfSky,
            HoloVoiceTokens.LiveEmerald,
            HoloVoiceTokens.AttentionAmber,
            HoloVoiceTokens.DangerRose,
            HoloVoiceTokens.SpeakerViolet,
            HoloVoiceTokens.InputPlaceholder,
            HoloVoiceTokens.QrInk,
        )
        darkInk.forEach { color ->
            assertTrue("ink token $color must stay dark (luminance<0.35)", color.luminance() < 0.35f)
        }
    }

    @Test
    fun primaryButtonIsDeepSlateNotPureBlack() {
        // The sanctioned light design uses a deep slate primary CTA with white content; the old
        // pure-black circular X / black buttons must not return as tokens.
        assertTrue(HoloVoiceTokens.PrimaryCtaContainer != Color.Black)
        assertTrue(HoloVoiceTokens.TextPrimary != Color.Black)
        assertEquals(0xFF24323B.toInt(), HoloVoiceTokens.PrimaryCtaContainer.toArgb())
        assertEquals(Color.White, HoloVoiceTokens.PrimaryCtaContent)
    }

    @Test
    fun uiSourcesContainNoPureBlackPaintOrColoredOnePixelBorders() {
        val uiDir = locateUiDir()
        val ktFiles = uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("ui source files should be found under $uiDir", ktFiles.size >= 12)

        val pureBlackLiteral = Regex("0[xX]FF000000")
        ktFiles.forEach { file ->
            val source = file.readText()
            assertFalse("${file.name} must not use Color.Black", source.contains("Color.Black"))
            assertFalse("${file.name} must not contain pure-black ARGB literal", pureBlackLiteral.containsMatchIn(source))
            // Decorative 1dp hairline borders are allowed only as the shared white glass rim
            // inside HoloVoiceTheme.spatialGlass. Focus rings are 2dp SelfSky and stay allowed.
            if (file.name != "HoloVoiceTheme.kt") {
                assertFalse(
                    "${file.name} must not declare a decorative 1.dp border; use spatialGlass rim",
                    source.contains(".border(1.dp"),
                )
            }
        }

        val themeSource = File(uiDir, "HoloVoiceTheme.kt").readText()
        assertTrue("spatialGlass must keep the white rim brush", themeSource.contains("surfaceRim"))
        assertTrue(themeSource.contains(".border(1.dp, surfaceRim"))
    }

    @Test
    fun vectorIconsUseWhiteFillSoRuntimeTintKeepsThemOnTheLightSystem() {
        val drawableDir = locateDrawableDir()
        val icons = drawableDir.listFiles { f -> f.isFile && f.extension == "xml" && f.name.startsWith("ic_hv_") }
            ?.toList().orEmpty()
        assertTrue("expected the ic_hv_* vector set under $drawableDir", icons.size >= 14)
        icons.forEach { icon ->
            val source = icon.readText()
            assertTrue("${icon.name} should be a vector", source.contains("<vector"))
            val fillColors = Regex("android:fillColor=\"([^\"]+)\"").findAll(source).map { it.groupValues[1] }.toList()
            assertTrue("${icon.name} must declare fill colors", fillColors.isNotEmpty())
            fillColors.forEach { fill ->
                assertEquals("${icon.name} fill $fill must be white for runtime tinting", "#FFFFFFFF", fill)
            }
        }
    }

    private fun locateUiDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/dev/holovoice/xr/ui"),
            File("app/src/main/kotlin/dev/holovoice/xr/ui"),
            File("../app/src/main/kotlin/dev/holovoice/xr/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("ui source directory not found; user.dir=${System.getProperty("user.dir")}")
    }

    private fun locateDrawableDir(): File {
        val candidates = listOf(
            File("src/main/res/drawable"),
            File("app/src/main/res/drawable"),
            File("../app/src/main/res/drawable"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("drawable directory not found; user.dir=${System.getProperty("user.dir")}")
    }
}
