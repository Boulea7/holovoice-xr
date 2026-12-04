package dev.holovoice.xr.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ModelSetupCopyTest {

    @Test
    fun chineseAndEnglishCopyAreCompleteAndLocaleSwitchable() {
        val zh = ModelSetupCopy.forLanguage(true)
        val en = ModelSetupCopy.forLanguage(false)
        assertTrue(zh.title.contains("离线模型"))
        assertEquals("Offline model setup", en.title)
        assertTrue(zh.startWithSize.contains("%s"))
        assertTrue(en.startWithSize.contains("%s"))
        // Every active/success phase has a non-empty label in both languages. The FAILED phase
        // intentionally returns the caller-supplied fallback (the UI maps error ids via errorText).
        for (phase in InstallPhase.entries) {
            if (phase == InstallPhase.FAILED) continue
            assertTrue("zh $phase", zh.phaseLabel(phase).isNotBlank())
            assertTrue("en $phase", en.phaseLabel(phase).isNotBlank())
        }
        assertEquals("fallback", zh.phaseLabel(InstallPhase.FAILED, "fallback"))
        assertEquals("", zh.phaseLabel(InstallPhase.FAILED))
        // Error ids map to localized text.
        assertTrue(zh.errorText("checksum").contains("SHA-256"))
        assertTrue(en.errorText("checksum").contains("SHA-256"))
        assertTrue(zh.errorText("network").isNotBlank())
        assertTrue(en.errorText("cancelled").isNotBlank())
        assertEquals("", zh.errorText(null))
        assertEquals(zh.errorText("unknown-code"), zh.errorUnknown)
    }

    @Test
    fun currentCopyFollowsDefaultLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            assertTrue(ModelSetupCopy.current().title.contains("离线模型"))
            Locale.setDefault(Locale.US)
            assertEquals("Offline model setup", ModelSetupCopy.current().title)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun sizeAndPercentFormatsAreLocaleNeutral() {
        val en = ModelSetupCopy.forLanguage(false)
        assertEquals("420.0 MB", en.sizeFormat.format(420.0))
        assertEquals("73%", en.percentFormat.format(73))
    }
}
