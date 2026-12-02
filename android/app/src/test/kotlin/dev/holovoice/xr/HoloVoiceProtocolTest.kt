package dev.holovoice.xr

import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoloVoiceProtocolTest {

    @Test
    fun parsesFlatAndPayloadWrappedCaptionFrames() {
        val flatPartial = """
            {
              "type": "caption.partial",
              "ts_ms": 1700000100,
              "segment": {
                "id": "seg-1",
                "utterance_id": "utt-1",
                "speaker_id": "kenji",
                "speaker_name": "Kenji",
                "is_self": false,
                "text": "テスト字幕",
                "lang": "ja",
                "confidence": 0.91,
                "start_ms": 1200,
                "end_ms": 1900,
                "anchor": { "azimuth_deg": 14.0, "elevation_deg": -3.0, "distance_m": 1.85, "pinned": false }
              }
            }
        """.trimIndent()

        val parsedPartial = HoloVoiceProtocol.parseServerEvent(flatPartial) as? HoloVoiceProtocol.ServerEvent.CaptionUpdate
        assertNotNull(parsedPartial)
        assertEquals("utt-1", parsedPartial!!.segment.utteranceId)
        assertFalse(parsedPartial.segment.isFinal)
        assertEquals("Kenji", parsedPartial.segment.speakerName)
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
                  "speakerId": "kenji",
                  "speakerName": "Kenji",
                  "isSelf": false,
                  "text": "テスト字幕です。",
                  "translation": "These are test captions.",
                  "lang": "ja",
                  "targetLang": "en",
                  "confidence": 0.97,
                  "startMs": 1200,
                  "endMs": 2800
                }
              }
            }
        """.trimIndent()

        val parsedFinal = HoloVoiceProtocol.parseServerEvent(wrappedFinal) as? HoloVoiceProtocol.ServerEvent.CaptionUpdate
        assertNotNull(parsedFinal)
        assertTrue(parsedFinal!!.segment.isFinal)
        assertEquals("These are test captions.", parsedFinal.segment.translation)
    }

    @Test
    fun parsesSnapshotAndHealthWithProvidersReadyAndAvailableAliases() {
        val healthJson = """
            {
              "ok": true,
              "version": "0.1.0",
              "provider": "openai",
              "running": true,
              "sample_rate_hz": 16000,
              "ws_path": "/ws/captions",
              "sse_path": "/api/v1/events",
              "speakers_count": 4,
              "providers_ready": { "demo": true, "openai": true, "doubao": false, "local": true }
            }
        """.trimIndent()

        val health = HoloVoiceProtocol.parseHealth(healthJson)
        assertNotNull(health)
        assertEquals(ProviderKind.OPENAI_REALTIME, health!!.provider)
        assertTrue(health.readiness.openai)
        assertFalse(health.readiness.doubao)
        assertTrue(health.readiness.local)

        val snapshotJson = """
            {
              "type": "snapshot",
              "ts_ms": 1700000000,
              "provider": "demo",
              "speakers": [
                { "id": "me", "name": "Me", "role": "self", "color_hex": "#38BDF8", "enrolled": true },
                { "id": "alice", "name": "Alice", "role": "interlocutor", "color_hex": "#A78BFA" }
              ],
              "segments": []
            }
        """.trimIndent()
        val snap = HoloVoiceProtocol.parseServerEvent(snapshotJson) as? HoloVoiceProtocol.ServerEvent.Snapshot
        assertNotNull(snap)
        assertEquals(2, snap!!.speakers.size)
        assertTrue(snap.speakers[0].isSelf)
        assertTrue(snap.speakers[0].enrolled)
    }

    @Test
    fun encodesClientFramesAndConvertsDaemonUrlsCleanly() {
        val anchorFrame = HoloVoiceProtocol.encodeSpeakerAnchor(
            "alice",
            SpatialAnchor3D(azimuthDeg = -22f, elevationDeg = -4f, distanceM = 1.7f, pinned = true),
        )
        assertTrue(anchorFrame.contains("\"type\":\"speaker.anchor\""))
        assertTrue(anchorFrame.contains("\"speaker_id\":\"alice\""))
        assertTrue(anchorFrame.contains("\"pinned\":true"))

        val providerFrame = HoloVoiceProtocol.encodeProviderSelect(ProviderKind.DOUBAO_REALTIME, "zh", true)
        assertTrue(providerFrame.contains("\"provider\":\"doubao\""))
        assertTrue(providerFrame.contains("\"bilingual\":true"))

        assertEquals("ws://127.0.0.1:9488/ws/captions", HoloVoiceDaemonClient.toWebSocketUrl("http://127.0.0.1:9488/", "/ws/captions"))
        assertEquals("https://example.org/api/v1/health", HoloVoiceDaemonClient.toHttpUrl("wss://example.org", "/api/v1/health"))

        // PCM16 little-endian byte order check
        val pcmBytes = PcmAudioStreamer.shortsToLittleEndianBytes(shortArrayOf(0x0102, -1))
        assertEquals(4, pcmBytes.size)
        assertEquals(0x02.toByte(), pcmBytes[0])
        assertEquals(0x01.toByte(), pcmBytes[1])
        assertEquals(0xFF.toByte(), pcmBytes[2])
        assertEquals(0xFF.toByte(), pcmBytes[3])
    }
}
