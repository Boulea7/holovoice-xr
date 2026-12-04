package dev.holovoice.xr

import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.audio.PcmReplayRingBuffer
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.TranslationBackend
import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoloVoiceProtocolTest {

    @Test
    fun parsesFlatAndPayloadWrappedV2CaptionFramesWithTierAndRole() {
        val flatPartial = """
            {
              "type": "caption.partial",
              "ts_ms": 1700000100,
              "segment": {
                "id": "seg-1",
                "utterance_id": "utt-1",
                "speaker_id": "speaker-2",
                "speaker_name": "Speaker 2",
                "is_self": false,
                "text": "テスト字幕",
                "lang": "ja",
                "confidence": 0.91,
                "start_ms": 1200,
                "end_ms": 1900,
                "source_role": "interlocutor_mic",
                "compute_tier": "phone_companion",
                "anchor": { "azimuth_deg": 14.0, "elevation_deg": -3.0, "distance_m": 1.85, "pinned": false }
              }
            }
        """.trimIndent()

        val parsedPartial = HoloVoiceProtocol.parseServerEvent(flatPartial) as? HoloVoiceProtocol.ServerEvent.CaptionUpdate
        assertNotNull(parsedPartial)
        assertEquals("utt-1", parsedPartial!!.segment.utteranceId)
        assertFalse(parsedPartial.segment.isFinal)
        assertEquals("Speaker 2", parsedPartial.segment.speakerName)
        assertEquals(ComputeTier.PHONE_COMPANION, parsedPartial.segment.computeTier)
        assertEquals("interlocutor_mic", parsedPartial.segment.sourceRole)
        assertEquals(14f, parsedPartial.segment.anchor!!.azimuthDeg, 0.01f)

        // Payload-wrapped camelCase final frame
        val wrappedFinal = """
            {
              "type": "caption.final",
              "tsMs": 1700000500,
              "payload": {
                "segment": {
                  "id": "seg-1",
                  "utteranceId": "utt-1",
                  "speakerId": "speaker-2",
                  "speakerName": "Speaker 2",
                  "isSelf": false,
                  "text": "テスト字幕です。",
                  "translation": "These are test captions.",
                  "lang": "ja",
                  "targetLang": "en",
                  "confidence": 0.97,
                  "startMs": 1200,
                  "endMs": 2800,
                  "computeTier": "cloud_realtime"
                }
              }
            }
        """.trimIndent()

        val parsedFinal = HoloVoiceProtocol.parseServerEvent(wrappedFinal) as? HoloVoiceProtocol.ServerEvent.CaptionUpdate
        assertNotNull(parsedFinal)
        assertTrue(parsedFinal!!.segment.isFinal)
        assertEquals("These are test captions.", parsedFinal.segment.translation)
        assertEquals(ComputeTier.CLOUD_REALTIME, parsedFinal.segment.computeTier)
    }

    @Test
    fun parsesV2HealthLocalWorkerTranslatorAuthMdnsAndPairingClaim() {
        val healthJson = """
            {
              "ok": true,
              "version": "0.2.0",
              "provider": "local",
              "running": true,
              "sample_rate_hz": 16000,
              "ws_path": "/ws/captions",
              "companion_ws_path": "/ws/companion",
              "sse_path": "/api/v1/events",
              "speakers_count": 2,
              "providers_ready": { "local": true, "openai": true, "doubao": false, "deepgram": true },
              "local_worker": {
                "url": "http://127.0.0.1:9489",
                "connected": true,
                "backend": "sherpa",
                "neural_speaker_embedder": true,
                "embedding_dim": 192
              },
              "translator": { "provider": "ollama", "ready": true, "target_lang": "zh", "bilingual": true },
              "auth": { "mode": "lan", "lan_bearer_required": true, "loopback_trusted": true },
              "mdns": { "enabled": true, "service": "_holovoice._tcp" }
            }
        """.trimIndent()

        val health = HoloVoiceProtocol.parseHealth(healthJson)
        assertNotNull(health)
        assertEquals(ProviderKind.MAC_LAN_DAEMON, health!!.provider)
        assertEquals("/ws/companion", health.companionWsPath)
        assertTrue(health.readiness.local)
        assertTrue(health.readiness.openai)
        assertFalse(health.readiness.doubao)
        assertTrue(health.readiness.deepgram)
        assertTrue(health.readiness.translatorReady)
        assertEquals("ollama", health.readiness.translatorProvider)
        assertTrue(health.localWorker.neuralSpeakerEmbedder)
        assertEquals(192, health.localWorker.embeddingDim)
        assertTrue(health.mdnsEnabled)

        val token = HoloVoiceProtocol.parsePairingClaimResponse("""{"ok":true,"bearer_token":"tok_abc123"}""")
        assertEquals("tok_abc123", token)
    }

    @Test
    fun encodesV2ClientFramesStereoWsUrlAndPcmReplayRing() {
        val anchorFrame = HoloVoiceProtocol.encodeSpeakerAnchor(
            "speaker-1",
            SpatialAnchor3D(azimuthDeg = -22f, elevationDeg = -4f, distanceM = 1.7f, pinned = true, anchorSource = "gaze_pin"),
        )
        assertTrue(anchorFrame.contains("\"type\":\"speaker.anchor\""))
        assertTrue(anchorFrame.contains("\"speaker_id\":\"speaker-1\""))
        assertTrue(anchorFrame.contains("\"pinned\":true"))

        val enrollFrame = HoloVoiceProtocol.encodeEnrollRequest(
            speakerId = "me",
            name = "Me",
            durationMs = 2600L,
            pcmBase64 = "AAAA",
            embedding = List(192) { 0.1f },
        )
        assertTrue(enrollFrame.contains("\"pcm_b64\":\"AAAA\""))
        assertTrue(enrollFrame.contains("\"embedding\":["))

        val cfgPatch = HoloVoiceProtocol.encodeConfigPatch(
            provider = ProviderKind.DEEPGRAM_NOVA3,
            targetLang = "zh",
            bilingual = true,
            translationBackend = TranslationBackend.LOCAL_LLM,
            translationEndpoint = "http://127.0.0.1:8080/v1/chat/completions",
            translationModel = "HY-MT1.5-1.8B",
        )
        assertTrue(cfgPatch.contains("\"provider\":\"deepgram\""))
        assertTrue(cfgPatch.contains("\"translator\":\"local\""))
        assertTrue(cfgPatch.contains("\"translate_model\":\"HY-MT1.5-1.8B\""))

        // ?channels=2 fix + source_role + token URL builder
        val stereoWs = HoloVoiceDaemonClient.buildCaptionsWebSocketUrl(
            baseUrl = "http://127.0.0.1:9488/",
            path = "/ws/captions",
            channels = 2,
            sourceRole = "wearer_mic",
            token = "pair-xyz",
        )
        assertEquals("ws://127.0.0.1:9488/ws/captions?channels=2&source_role=wearer_mic&token=pair-xyz", stereoWs)
        assertEquals("https://example.org/api/v1/health", HoloVoiceDaemonClient.toHttpUrl("wss://example.org", "/api/v1/health"))

        // PCM16 LE roundtrip & stereo split
        val samples = shortArrayOf(0x0102, -1, 1000, -1000)
        val pcmBytes = PcmAudioStreamer.shortsToLittleEndianBytes(samples)
        assertArrayEquals(samples, PcmAudioStreamer.littleEndianBytesToShorts(pcmBytes))
        val (left, right) = PcmAudioStreamer.splitStereoInterleaved(samples)
        assertArrayEquals(shortArrayOf(0x0102, 1000), left)
        assertArrayEquals(shortArrayOf(-1, -1000), right)

        // Audio source cascade preserves room interlocutors (UNPROCESSED -> CAMCORDER -> MIC)
        assertEquals(
            listOf(AudioSourceMode.UNPROCESSED, AudioSourceMode.CAMCORDER, AudioSourceMode.MIC),
            PcmAudioStreamer.sourceCascade(AudioSourceMode.UNPROCESSED),
        )

        // 1.0s PCM Replay Ring retains only newest bytes cleanly on overflow
        val ring = PcmReplayRingBuffer(maxBytes = 8)
        ring.append(byteArrayOf(1, 2, 3, 4))
        ring.append(byteArrayOf(5, 6, 7, 8))
        ring.append(byteArrayOf(9, 10, 11, 12))
        assertEquals(8, ring.sizeBytes())
        assertArrayEquals(byteArrayOf(5, 6, 7, 8, 9, 10, 11, 12), ring.snapshotBytes())
    }

    @Test
    fun parsesEventsArrayLegacySingleEventAndRawSenseVoiceTags() {
        fun eventsOf(json: String): List<String> =
            HoloVoiceProtocol.parseEvents(Json.parseToJsonElement(json).jsonObject)

        assertEquals(
            listOf("laughter", "applause", "music"),
            eventsOf("""{"events":["laughter","applause","music"]}"""),
        )
        // Legacy single `event` field carrying a raw SenseVoice tag is normalized.
        assertEquals(listOf("applause"), eventsOf("""{"event":"<|Applause|>"}"""))
        // Stable ids pass through; raw aliases normalize; duplicates collapse in order.
        assertEquals(
            listOf("laughter", "audio_event", "music", "other"),
            eventsOf("""{"events":["laughter","aed","bgm","event_unk","laughter"]}"""),
        )
        // Missing or empty event vocabulary yields an empty list, never null.
        assertEquals(emptyList<String>(), eventsOf("{}"))
        assertEquals(emptyList<String>(), eventsOf("""{"events":[]}"""))
        assertEquals(emptyList<String>(), eventsOf("""{"events":["  ",""]}"""))

        // Full caption frame maps the array onto CaptionSegment.events for the T17 UI.
        val frame = """{"type":"caption.final","segment":{"text":"哈哈","events":["laughter","cough"]}}"""
        val update = HoloVoiceProtocol.parseServerEvent(frame) as? HoloVoiceProtocol.ServerEvent.CaptionUpdate
        assertNotNull(update)
        assertEquals(listOf("laughter", "cough"), update!!.segment.events)
    }
}
