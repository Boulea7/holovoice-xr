package dev.holovoice.xr.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AsrRecognitionSettingsTest {

    @Test
    fun languageWireIdsMapToSenseVoiceTagsAndBack() {
        assertEquals(AsrLanguage.AUTO, AsrLanguage.fromWire(null))
        assertEquals(AsrLanguage.AUTO, AsrLanguage.fromWire(""))
        assertEquals(AsrLanguage.AUTO, AsrLanguage.fromWire("french"))
        assertEquals(AsrLanguage.ZH, AsrLanguage.fromWire("ZH"))
        assertEquals(AsrLanguage.EN, AsrLanguage.fromWire(" en "))
        assertEquals(AsrLanguage.JA, AsrLanguage.fromWire("ja"))
        assertEquals(AsrLanguage.KO, AsrLanguage.fromWire("ko"))
        assertEquals(AsrLanguage.YUE, AsrLanguage.fromWire("yue"))

        assertEquals("auto", AsrConfigPlan.senseVoiceLanguageTag(AsrRecognitionSettings()))
        assertEquals("zh", AsrConfigPlan.senseVoiceLanguageTag(AsrRecognitionSettings(language = AsrLanguage.ZH)))
        assertEquals("yue", AsrConfigPlan.senseVoiceLanguageTag(AsrRecognitionSettings(language = AsrLanguage.YUE)))
    }

    @Test
    fun hotwordsAreTrimmedDeduplicatedAndBounded() {
        val settings = AsrRecognitionSettings.fromTerms(
            listOf(
                "  HoloVoice  ",
                "HoloVoice",
                "空间字幕",
                "   ",
                "",
                "术语A",
                "术语A",
            ),
        )
        assertEquals(listOf("HoloVoice", "空间字幕", "术语A"), settings.normalizedHotwords())
    }

    @Test
    fun hotwordListIsCappedAtMaxTermsAndLongTermsAreDropped() {
        val many = (1..(AsrRecognitionSettings.MAX_TERMS + 50)).map { "term-$it" }
        val capped = AsrRecognitionSettings.fromTerms(many).normalizedHotwords()
        assertEquals(AsrRecognitionSettings.MAX_TERMS, capped.size)
        assertEquals("term-1", capped.first())
        assertEquals("term-${AsrRecognitionSettings.MAX_TERMS}", capped.last())

        val longTerm = "x".repeat(AsrRecognitionSettings.MAX_TERM_LENGTH + 1)
        val withLong = AsrRecognitionSettings.fromTerms(listOf(longTerm, "ok"))
        assertEquals(listOf("ok"), withLong.normalizedHotwords())
    }

    @Test
    fun hotwordsFileContentUsesOnePhrasePerLineWithTrailingNewline() {
        val settings = AsrRecognitionSettings.fromTerms(listOf("朱丽楠", "HoloVoice", "朱丽楠"))
        val content = AsrConfigPlan.formatHotwordsFileContent(settings)
        assertEquals("朱丽楠\nHoloVoice\n", content)
        // The upstream sherpa hotwords file convention is one term per line.
        assertEquals(2, content.lines().filter { it.isNotEmpty() }.size)
    }

    @Test
    fun emptyHotwordsProduceNoFileContentAndNoConfigPath() {
        val settings = AsrRecognitionSettings()
        assertEquals("", AsrConfigPlan.formatHotwordsFileContent(settings))
        assertNull(AsrConfigPlan.hotwordsFilePath(settings, File("/tmp/hotwords.txt")))
        assertNull(AsrConfigPlan.hotwordsFilePath(AsrRecognitionSettings.fromTerms(listOf("  ")), null))
    }

    @Test
    fun hotwordsConfigPathUsesSuppliedWritableFileOnlyWhenVocabularyExists() {
        val file = File("/data/data/dev.holovoice.xr/files/holovoice_hotwords.txt")
        val settings = AsrRecognitionSettings.fromTerms(listOf("专名"))
        assertEquals(file.absolutePath, AsrConfigPlan.hotwordsFilePath(settings, file))
    }

    @Test
    fun hotwordScoreIsCoercedIntoSafeRange() {
        assertEquals(AsrRecognitionSettings.DEFAULT_HOTWORD_SCORE, AsrRecognitionSettings().normalizedHotwordScore, 0.0001f)
        assertEquals(AsrRecognitionSettings.MIN_HOTWORD_SCORE, AsrRecognitionSettings(hotwordScore = 0f).normalizedHotwordScore, 0.0001f)
        assertEquals(AsrRecognitionSettings.MAX_HOTWORD_SCORE, AsrRecognitionSettings(hotwordScore = 99f).normalizedHotwordScore, 0.0001f)
        assertTrue(
            AsrConfigPlan.hotwordsScore(AsrRecognitionSettings(hotwordScore = 2.0f)) == 2.0f,
        )
    }
}
