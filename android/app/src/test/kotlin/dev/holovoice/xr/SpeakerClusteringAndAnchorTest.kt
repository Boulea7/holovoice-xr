package dev.holovoice.xr

import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import dev.holovoice.xr.spatial.SpatialAnchorEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpeakerClusteringAndAnchorTest {

    @Test
    fun canonicalSpeakerColorsAndPaletteWrapDeterministically() {
        val engine = SpeakerClusteringEngine()
        assertEquals("#38BDF8", engine.colorForSpeaker("me", 0))
        assertEquals("#A78BFA", engine.colorForSpeaker("alice", 1))
        assertEquals("#34D399", engine.colorForSpeaker("kenji", 2))
        assertEquals("#F472B6", engine.colorForSpeaker("mina", 3))
        assertEquals(SpeakerClusteringEngine.CANONICAL_PALETTE[0], engine.colorForSpeaker("guest-1", 0))
        assertEquals(
            SpeakerClusteringEngine.CANONICAL_PALETTE[0],
            engine.colorForSpeaker("guest-8", SpeakerClusteringEngine.CANONICAL_PALETTE.size),
        )
    }

    @Test
    fun voiceprintMatchingSelfBiasAnd400msFlickerHysteresis() {
        val engine = SpeakerClusteringEngine(matchThreshold = 0.72f, selfNearFieldBias = 0.08f, flickerHysteresisMs = 400L)
        val selfVec = List(16) { if (it == 0) 1f else 0f }
        val aliceVec = List(16) { if (it == 1) 1f else 0f }
        val speakers = listOf(
            SpeakerProfile(id = "me", name = "Me", role = SpeakerRole.SELF, enrolled = true, voiceprintVector = selfVec),
            SpeakerProfile(id = "alice", name = "Alice", role = SpeakerRole.INTERLOCUTOR, enrolled = true, voiceprintVector = aliceVec),
        )

        val first = engine.classifyEmbedding(selfVec, nearFieldRms = 0.25f, speakers = speakers, timestampMs = 1000L)
        assertEquals("me", first.speakerId)
        assertTrue(first.isSelf)
        assertFalse(first.heldByHysteresis)

        // Rapid crosstalk 180ms later (< 400ms) is suppressed by flicker hysteresis
        val flickered = engine.classifyEmbedding(aliceVec, nearFieldRms = 0.10f, speakers = speakers, timestampMs = 1180L)
        assertEquals("me", flickered.speakerId)
        assertTrue(flickered.heldByHysteresis)

        // Genuine turn switch >= 400ms later commits cleanly to Alice
        val switched = engine.classifyEmbedding(aliceVec, nearFieldRms = 0.10f, speakers = speakers, timestampMs = 1450L)
        assertEquals("alice", switched.speakerId)
        assertFalse(switched.isSelf)
        assertFalse(switched.heldByHysteresis)
    }

    @Test
    fun stereoChannelSplitAndPcmVoiceprintExtraction() {
        val engine = SpeakerClusteringEngine()
        val selfTurn = engine.classifyStereoSplit(leftRms = 0.65f, rightRms = 0.12f)
        assertTrue(selfTurn.isSelf)
        assertEquals("me", selfTurn.speakerId)

        val otherTurn = engine.classifyStereoSplit(leftRms = 0.08f, rightRms = 0.58f, fallbackInterlocutorId = "kenji")
        assertFalse(otherTurn.isSelf)
        assertEquals("kenji", otherTurn.speakerId)

        val frameA = PcmAudioStreamer.synthesizeVocalFrame(1600, 0L)
        val frameB = PcmAudioStreamer.synthesizeVocalFrame(1600, 1600L)
        val embA = engine.extractVoiceprintEmbedding(frameA, 16000)
        val embB = engine.extractVoiceprintEmbedding(frameB, 16000)
        assertEquals(16, embA.size)
        assertTrue("Similar vocal frames should yield high cosine similarity", engine.cosineSimilarity(embA, embB) > 0.85f)
    }

    @Test
    fun spatialAnchorEmaDeadbandChinOffsetAndOffFovChevrons() {
        val anchors = SpatialAnchorEngine()

        // Billboard offset places captions cleanly at y - 0.35m for 0 deg elevation
        val (x0, y0, z0) = anchors.sphericalToBillboardPosition(azimuthDeg = 0f, elevationDeg = 0f, distanceM = 2.0f)
        assertEquals(0f, x0, 0.001f)
        assertEquals(-0.35f, y0, 0.001f)
        assertEquals(-2.0f, z0, 0.001f)

        // 8cm deadband suppresses micro-jitter; larger move smooths via EMA alpha=0.15
        val p1 = anchors.smoothAnchorPosition("alice", Triple(0f, -0.35f, -1.70f))
        val jitter = anchors.smoothAnchorPosition("alice", Triple(0.03f, -0.35f, -1.70f))
        assertEquals(p1, jitter)

        val moved = anchors.smoothAnchorPosition("alice", Triple(1.0f, -0.35f, -1.70f))
        assertEquals(0.15f, moved.first, 0.005f)

        // Off-FOV detection at >= 32 degrees
        val mina = SpeakerProfile(
            id = "mina",
            name = "Mina",
            anchor = SpatialAnchor3D(azimuthDeg = 42f, elevationDeg = -5f, distanceM = 1.95f),
        )
        val projCenter = anchors.projectSpeaker(mina, viewerYawDeg = 0f)
        assertEquals(FovVisibility.OFF_FOV_RIGHT, projCenter.visibility)

        val projTurned = anchors.projectSpeaker(mina, viewerYawDeg = 36f)
        assertEquals(FovVisibility.IN_FOV, projTurned.visibility)

        val leftSpeaker = mina.copy(id = "left", anchor = SpatialAnchor3D(azimuthDeg = -45f))
        val projLeft = anchors.projectSpeaker(leftSpeaker, viewerYawDeg = 0f)
        assertEquals(FovVisibility.OFF_FOV_LEFT, projLeft.visibility)

        // Camera2 normalized face box on right side maps to positive azimuth & negative chin elevation
        val rightFace = NormalizedFaceBox(left = 0.65f, top = 0.25f, right = 0.85f, bottom = 0.50f)
        val faceAnchor = anchors.anchorFromFaceBox(rightFace, viewerYawDeg = 0f)
        assertTrue(faceAnchor.azimuthDeg > 15f)
        assertTrue(abs(faceAnchor.distanceM - 1.32f) < 0.35f)
    }
}
