package dev.holovoice.xr

import dev.holovoice.xr.asr.OnDeviceSpeechEngine
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.model.TranslationBackend
import dev.holovoice.xr.models.OfflineModelRegistry
import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.network.DirectCloudAsrClient
import dev.holovoice.xr.network.PhoneCompanionReceiver
import dev.holovoice.xr.translate.ClausePrefixTranslator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

class OnDeviceAndTranslationTest {

    @Test
    fun translatorProbeRequiresSuccessfulResponseWithConfiguredModel() = runTest {
        val cfg = ProviderConfig(translationBackend = TranslationBackend.LOCAL_LLM, translationModel = "speech-mt")
        suspend fun probe(status: Int, body: String): Boolean {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture").body(body.toResponseBody()).build()
            }.build()
            return ClausePrefixTranslator(http).probeTranslator(cfg).first
        }
        assertFalse(probe(401, """{"error":"unauthorized"}"""))
        assertFalse(probe(404, """{"data":[{"id":"speech-mt"}]}"""))
        assertFalse(probe(200, """{"data":[{"id":"other"}]}"""))
        assertTrue(probe(200, """{"data":[{"id":"speech-mt"}]}"""))
    }

    @Test
    fun configuredCloudKeyDoesNotProveTranslationOrAuthorizeAnUnrelatedService() = runTest {
        val translator = ClausePrefixTranslator()
        val speechOnly = ProviderConfig(cloudApiKey = "unit-test", translationBackend = TranslationBackend.OPENAI)
        assertNull(translator.buildRequest("hello", "en", "zh", speechOnly))
        val paired = speechOnly.copy(translationApiKey = "unit-test")
        assertFalse(translator.probeTranslator(paired).first)
    }

    @Test
    fun phonePairingRequiresASecurePageReachableByThePhone() {
        assertNull(HoloVoiceDaemonClient.phoneBrowserPage("http://192.0.2.1:9488"))
        assertNull(HoloVoiceDaemonClient.phoneBrowserPage("https://127.0.0.1:9488"))
        assertNull(HoloVoiceDaemonClient.phoneBrowserPage("https://[::1]:9488"))
        assertEquals("https://companion.example/companion", HoloVoiceDaemonClient.phoneBrowserPage("https://companion.example"))
    }

    @Test
    fun offlineModelRegistryDetectsMissingAndCompleteModelPacks() {
        val root = Files.createTempDirectory("hv_models_test_").toFile()
        try {
            val emptyPack = OfflineModelRegistry.inspectDir(root)
            assertFalse(emptyPack.status.ready)
            assertFalse(emptyPack.status.vadReady)
            assertTrue(emptyPack.status.missingFiles.contains(OfflineModelRegistry.TEN_VAD_FILE))

            // Populate verified offline model layout
            File(root, OfflineModelRegistry.TEN_VAD_FILE).writeBytes(byteArrayOf(1, 2, 3))
            File(root, OfflineModelRegistry.CAMPPLUS_FILE).writeBytes(byteArrayOf(1, 2, 3))
            val xasr = File(root, OfflineModelRegistry.XASR_DIR).apply { mkdirs() }
            File(xasr, OfflineModelRegistry.XASR_ENCODER).writeBytes(byteArrayOf(1))
            File(xasr, OfflineModelRegistry.XASR_DECODER).writeBytes(byteArrayOf(1))
            File(xasr, OfflineModelRegistry.XASR_JOINER).writeBytes(byteArrayOf(1))
            File(xasr, OfflineModelRegistry.XASR_TOKENS).writeText("<blk> 0\n")

            val sv = File(root, OfflineModelRegistry.SENSEVOICE_DIR).apply { mkdirs() }
            File(sv, OfflineModelRegistry.SENSEVOICE_MODEL).writeBytes(byteArrayOf(1))
            File(sv, OfflineModelRegistry.SENSEVOICE_TOKENS).writeText("<blk> 0\n")

            val readyPack = OfflineModelRegistry.inspectDir(root)
            assertTrue(readyPack.status.ready)
            assertTrue(readyPack.status.vadReady)
            assertTrue(readyPack.status.streamingAsrReady)
            assertTrue(readyPack.status.senseVoiceReady)
            assertTrue(readyPack.status.speakerIdReady)
            assertEquals("TEN-VAD", readyPack.status.activeVadName)
            assertTrue(readyPack.status.missingFiles.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun asrTextCleaningAndLanguageDetection() {
        assertEquals("你好世界", OnDeviceSpeechEngine.cleanAsrText("<|zh|><|NEUTRAL|>▁你好世界"))
        assertEquals("ja", OnDeviceSpeechEngine.normalizeSenseVoiceTag("<|ja|>"))
        assertEquals("zh", OnDeviceSpeechEngine.detectPrimaryLangFromText("我们开始吧"))
        assertEquals("en", OnDeviceSpeechEngine.detectPrimaryLangFromText("Let us start now"))
        assertEquals("ja", OnDeviceSpeechEngine.detectPrimaryLangFromText("こんにちは世界"))
        assertEquals("ko", OnDeviceSpeechEngine.detectPrimaryLangFromText("안녕하세요"))
    }

    @Test
    fun clausePrefixTranslatorLocksCommittedClausesWithoutReTranslatingPrefix() = runTest {
        val calls = mutableListOf<String>()
        val translator = ClausePrefixTranslator(
            transportOverride = { req ->
                calls.add(req.sourceText)
                when (req.sourceText) {
                    "Hello everyone," -> "大家好，"
                    "welcome to Space Pro." -> "欢迎来到 Space Pro。"
                    "Hello everyone, welcome to Space Pro." -> "大家好，欢迎来到 Space Pro。"
                    else -> "TR:${req.sourceText}"
                }
            },
        )
        val cfg = ProviderConfig(
            bilingualEnabled = true,
            targetLang = "zh",
            translationBackend = TranslationBackend.LOCAL_LLM,
            translationEndpoint = "http://127.0.0.1:8080/v1/chat/completions",
            translationModel = "HY-MT1.5-1.8B",
        )

        // Clause 1 closes -> commits prefix
        val r1 = translator.translateUtterance("utt-1", "Hello everyone,", "en", isFinal = false, config = cfg, nowMs = 1000L)
        assertNotNull(r1)
        assertEquals("大家好，", r1!!.translatedText)
        assertTrue(r1.isPartial)
        assertEquals(listOf("Hello everyone,"), calls)

        // Clause 2 closes -> ONLY new clause is translated; clause 1 stays locked!
        val r2 = translator.translateUtterance("utt-1", "Hello everyone, welcome to Space Pro.", "en", isFinal = false, config = cfg, nowMs = 1800L)
        assertNotNull(r2)
        assertEquals("大家好，欢迎来到 Space Pro。", r2!!.translatedText)
        assertEquals(listOf("Hello everyone,", "welcome to Space Pro."), calls)

        // Final locks clean whole-utterance translation
        val rFinal = translator.translateUtterance("utt-1", "Hello everyone, welcome to Space Pro.", "en", isFinal = true, config = cfg, nowMs = 2400L)
        assertNotNull(rFinal)
        assertFalse(rFinal!!.isPartial)
        assertEquals("大家好，欢迎来到 Space Pro。", rFinal.translatedText)

        // OFF backend returns null truthfully
        assertNull(
            translator.translateUtterance(
                "utt-2",
                "No translation",
                "en",
                isFinal = true,
                config = cfg.copy(translationBackend = TranslationBackend.OFF),
            ),
        )

        // OpenAI & DeepL JSON response parsers
        assertEquals(
            "你好",
            translator.parseOpenAiTranslation("""{"choices":[{"message":{"content":"\"你好\""}}]}"""),
        )
        assertEquals(
            "Hello",
            translator.parseDeepLTranslation("""{"translations":[{"text":"Hello"}]}"""),
        )
    }

    @Test
    fun phoneCompanionRfc6455HandshakeAndDirectCloudFraming() {
        // RFC 6455 Section 1.3 official test vector
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            PhoneCompanionReceiver.computeWebSocketAccept("dGhlIHNhbXBsZSBub25jZQ=="),
        )
        val params = PhoneCompanionReceiver.parseQueryParams("/ws/companion?source_role=interlocutor_mic&speaker_name=Lin")
        assertEquals("interlocutor_mic", params["source_role"])
        assertEquals("Lin", params["speaker_name"])

        // OpenAI Realtime GA URL normalization strips ?model= and enforces ?intent=transcription
        assertEquals(
            "wss://api.openai.com/v1/realtime?intent=transcription",
            DirectCloudAsrClient.normalizeOpenAiRealtimeUrl("wss://api.openai.com/v1/realtime?model=gpt-4o-transcribe"),
        )

        // 16kHz -> 24kHz PCM16 resampling outputs exact 1.5x byte length
        val pcm16k = ByteArray(3200) // 1600 samples (100ms @ 16kHz)
        val pcm24k = DirectCloudAsrClient.resample16kTo24kPcm16(pcm16k)
        assertEquals(4800, pcm24k.size)

        // Doubao 4-byte Big-Endian binary header check
        val packet = DirectCloudAsrClient.encodeDoubaoPacket(
            msgType = 0x1,
            flags = 0x1,
            serialization = 0x1,
            gzip = true,
            seq = 1,
            payload = """{"test":true}""".toByteArray(),
        )
        assertEquals(0x11.toByte(), packet[0])
        assertEquals(0x11.toByte(), packet[1])
        assertEquals(0x11.toByte(), packet[2])
        assertEquals(0x00.toByte(), packet[3])
    }

    @Test
    fun runtimeStringsLocalizeChineseAndEnglishWithoutRawEnglishLeaks() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            assertTrue(RuntimeStrings.audioServiceNotificationText("离线端侧").contains("实时空间字幕"))
            assertTrue(RuntimeStrings.cloudConnectionFailed(null).contains("云端实时语音连接失败"))
            assertTrue(RuntimeStrings.daemonConnectionFailed(null).contains("Mac 引擎连接失败"))
            assertTrue(RuntimeStrings.phoneCompanionBindFailed(9490, null).contains("9490"))
            assertTrue(RuntimeStrings.micPermissionRevoked().contains("麦克风权限"))
            assertTrue(RuntimeStrings.sherpaLoadFailed("err").contains("模型加载失败"))
            assertEquals("离线端侧", RuntimeStrings.tierLabel(ComputeTier.ON_DEVICE_OFFLINE))

            Locale.setDefault(Locale.US)
            assertTrue(RuntimeStrings.audioServiceNotificationText("On-Device").contains("Live spatial captions active"))
            assertEquals("Cloud realtime connection failed", RuntimeStrings.cloudConnectionFailed(null))
            assertEquals("On-Device", RuntimeStrings.tierLabel(ComputeTier.ON_DEVICE_OFFLINE))
        } finally {
            Locale.setDefault(original)
        }
    }
}
