package dev.holovoice.xr.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenseVoiceTagsTest {

    @Test
    fun normalizesEmotionTagsAndDropsNeutralAndUnknown() {
        assertEquals("happy", SenseVoiceTags.normalizeEmotion("<|HAPPY|>"))
        assertEquals("sad", SenseVoiceTags.normalizeEmotion("<|SAD|>"))
        assertEquals("angry", SenseVoiceTags.normalizeEmotion("<|ANGRY|>"))
        assertEquals("surprised", SenseVoiceTags.normalizeEmotion("<|SURPRISED|>"))
        assertNull(SenseVoiceTags.normalizeEmotion("<|NEUTRAL|>"))
        assertNull(SenseVoiceTags.normalizeEmotion("<|EMO_UNKNOWN|>"))
        assertNull(SenseVoiceTags.normalizeEmotion(""))
        assertNull(SenseVoiceTags.normalizeEmotion(null))
    }

    @Test
    fun mapsNonSpeechEventsToStableWireIds() {
        assertEquals(SenseVoiceTags.EVENT_LAUGHTER, SenseVoiceTags.normalizeEvent("<|Laughter|>"))
        assertEquals(SenseVoiceTags.EVENT_APPLAUSE, SenseVoiceTags.normalizeEvent("<|Applause|>"))
        assertEquals(SenseVoiceTags.EVENT_MUSIC, SenseVoiceTags.normalizeEvent("<|BGM|>"))
        assertEquals(SenseVoiceTags.EVENT_MUSIC, SenseVoiceTags.normalizeEvent("<|Music|>"))
        assertEquals(SenseVoiceTags.EVENT_COUGH, SenseVoiceTags.normalizeEvent("<|Cough|>"))
        assertEquals(SenseVoiceTags.EVENT_CRY, SenseVoiceTags.normalizeEvent("<|Cry|>"))
        assertEquals(SenseVoiceTags.EVENT_BREATH, SenseVoiceTags.normalizeEvent("<|Breath|>"))
        assertEquals(SenseVoiceTags.EVENT_OTHER, SenseVoiceTags.normalizeEvent("<|Event_UNK|>"))
        // Default speech and control tags are not event badges.
        assertNull(SenseVoiceTags.normalizeEvent("<|Speech|>"))
        assertNull(SenseVoiceTags.normalizeEvent("<|zh|>"))
        assertNull(SenseVoiceTags.normalizeEvent(null))
    }

    @Test
    fun extractsEmbeddedTagsAndReturnsCleanText() {
        val raw = "<|zh|><|HAPPY|><|Laughter|>大家好啊▁哈哈"
        val extracted = SenseVoiceTags.extractFromText(raw)
        assertEquals("大家好啊 哈哈", extracted.cleanedText)
        assertEquals("happy", extracted.emotion)
        assertEquals(listOf(SenseVoiceTags.EVENT_LAUGHTER), extracted.events)
    }

    @Test
    fun extractsMultipleEventsAndDeduplicates() {
        val raw = "<|en|><|NEUTRAL|><|Applause|><|Applause|>Thank you"
        val extracted = SenseVoiceTags.extractFromText(raw)
        assertEquals("Thank you", extracted.cleanedText)
        assertNull(extracted.emotion)
        assertEquals(listOf(SenseVoiceTags.EVENT_APPLAUSE), extracted.events)
    }

    @Test
    fun emptyAndTaglessTextIsHandledTruthfully() {
        val empty = SenseVoiceTags.extractFromText("")
        assertEquals("", empty.cleanedText)
        assertNull(empty.emotion)
        assertTrue(empty.events.isEmpty())

        val plain = SenseVoiceTags.extractFromText("我们开始会议")
        assertEquals("我们开始会议", plain.cleanedText)
        assertNull(plain.emotion)
        assertTrue(plain.events.isEmpty())
    }

    @Test
    fun engineTextCleaningStillStripsAllSenseVoiceTags() {
        // Existing contract from OnDeviceAndTranslationTest stays intact.
        assertEquals("你好世界", OnDeviceSpeechEngine.cleanAsrText("<|zh|><|NEUTRAL|>▁你好世界"))
        assertEquals("ja", OnDeviceSpeechEngine.normalizeSenseVoiceTag("<|ja|>"))
    }
}
