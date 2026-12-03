package dev.holovoice.xr

import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.diarize.VoiceprintStore
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.NormalizedFaceBox
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import dev.holovoice.xr.model.VadTelemetry
import dev.holovoice.xr.spatial.CraniumFaceTrack
import dev.holovoice.xr.spatial.RadialSeatPreset
import dev.holovoice.xr.spatial.SpatialAnchorEngine
import dev.holovoice.xr.spatial.StagePoseSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class SpeakerClusteringAndAnchorTest {

    private fun basis192(index: Int, secondIndex: Int = -1, secondWeight: Float = 0f): List<Float> {
        val raw = FloatArray(192)
        raw[index] = 1f
        if (secondIndex in 0 until 192) raw[secondIndex] = secondWeight
        return SpeakerClusteringEngine.l2Normalize(raw)
    }

    @Test
    fun projectedCaptionMovesDownWhenTheWearerLooksUp() {
        val engine = dev.holovoice.xr.spatial.SpatialAnchorEngine()
        val speaker = dev.holovoice.xr.model.SpeakerProfile(id = "guest", name = "Guest")
        val level = engine.projectSpeaker(speaker, viewerYawDeg = 0f)
        val lookingUp = engine.projectSpeaker(speaker, viewerYawDeg = 0f, viewerPitchDeg = 8f)
        assertTrue(lookingUp.normalizedY > level.normalizedY)
        assertEquals(level.normalizedX, lookingUp.normalizedX, 0.001f)
    }

    @Test
    fun speakerPaletteWrapsDeterministicallyWithoutHardcodedPersonas() {
        val engine = SpeakerClusteringEngine()
        assertEquals("#38BDF8", engine.colorForSpeaker("me", 0))
        assertEquals(SpeakerClusteringEngine.CANONICAL_PALETTE[0], engine.colorForSpeaker("speaker-1", 0))
        assertEquals(
            SpeakerClusteringEngine.CANONICAL_PALETTE[0],
            engine.colorForSpeaker("speaker-8", SpeakerClusteringEngine.CANONICAL_PALETTE.size),
        )
    }

    @Test
    fun campp192Threshold052EmaUpdateShortUtteranceGateAndHysteresis() {
        val engine = SpeakerClusteringEngine(
            matchThreshold = 0.52f,
            centroidEmaAlpha = 0.15f,
            minClusterSpeechMs = 1000L,
            selfNearFieldBias = 0.08f,
            flickerHysteresisMs = 400L,
        )
        val selfVec = basis192(0)
        val spk1Vec = basis192(1)
        val spk2Vec = basis192(2)

        val speakers = listOf(
            SpeakerProfile(id = "me", name = "Me", role = SpeakerRole.SELF, enrolled = true, voiceprintVector = selfVec),
            SpeakerProfile(id = "speaker-1", name = "Speaker 1", role = SpeakerRole.INTERLOCUTOR, voiceprintVector = spk1Vec),
        )

        // 1. Clean >= 1.0s wearer speech matches "me"
        val first = engine.classifyEmbedding(selfVec, nearFieldRms = 0.25f, speakers = speakers, timestampMs = 1000L, speechDurationMs = 1400L)
        assertEquals("me", first.speakerId)
        assertTrue(first.isSelf)
        assertFalse(first.heldByHysteresis)
        assertNull(first.updatedCentroid) // Enrolled wearer centroid stays anchored

        // 2. Rapid crosstalk 180ms later (< 400ms) is held by hysteresis
        val flickered = engine.classifyEmbedding(spk1Vec, nearFieldRms = 0.06f, speakers = speakers, timestampMs = 1180L, speechDurationMs = 1200L)
        assertEquals("me", flickered.speakerId)
        assertTrue(flickered.heldByHysteresis)

        // 3. Genuine interlocutor turn >= 400ms later & >= 1.0s updates EMA centroid
        val slightlyDriftedSpk1 = basis192(1, secondIndex = 3, secondWeight = 0.4f)
        val matched = engine.classifyEmbedding(slightlyDriftedSpk1, nearFieldRms = 0.05f, speakers = speakers, timestampMs = 1600L, speechDurationMs = 1350L)
        assertEquals("speaker-1", matched.speakerId)
        assertFalse(matched.isSelf)
        assertFalse(matched.createdNewSpeaker)
        assertNotNull(matched.updatedCentroid)
        assertEquals(192, matched.updatedCentroid!!.size)
        assertTrue(matched.updatedCentroid!![3] > 0f)

        // 4. Short utterance (< 1.0s) from an unseen voice MUST NOT spawn Speaker 2 or pollute centroids!
        val shortBurst = engine.classifyEmbedding(spk2Vec, nearFieldRms = 0.05f, speakers = speakers, timestampMs = 2400L, speechDurationMs = 420L)
        assertFalse(shortBurst.createdNewSpeaker)
        assertTrue(shortBurst.shortUtteranceGated)
        assertNull(shortBurst.updatedCentroid)
        assertEquals("speaker-1", shortBurst.speakerId)

        // 5. Clean >= 1.0s utterance from unseen voice spawns Speaker 2 with 192-dim centroid!
        val newSpeaker = engine.classifyEmbedding(spk2Vec, nearFieldRms = 0.05f, speakers = speakers, timestampMs = 3200L, speechDurationMs = 1250L)
        assertEquals("speaker-2", newSpeaker.speakerId)
        assertEquals("Speaker 2", newSpeaker.speakerName)
        assertTrue(newSpeaker.createdNewSpeaker)
        assertFalse(newSpeaker.shortUtteranceGated)
        assertEquals(192, newSpeaker.updatedCentroid!!.size)
    }

    @Test
    fun voiceprintStorePersistsAndReloads192DimSelfAndNamedSpeakers() {
        val tmpFile = File.createTempFile("holovoice_vp_test_", ".json")
        tmpFile.deleteOnExit()
        val store = VoiceprintStore(tmpFile)

        val selfVec = basis192(5)
        val friendVec = basis192(9)
        val saved = listOf(
            SpeakerClusteringEngine.defaultSelfSpeaker().copy(enrolled = true, confidence = 0.96f, voiceprintVector = selfVec),
            SpeakerProfile(id = "speaker-1", name = "张三", role = SpeakerRole.INTERLOCUTOR, enrolled = true, voiceprintVector = friendVec),
        )
        assertTrue(store.saveSpeakers(saved))

        val reloaded = store.loadSpeakers()
        assertEquals(2, reloaded.size)
        assertTrue(reloaded.first { it.isSelf }.enrolled)
        assertEquals(192, reloaded.first { it.isSelf }.voiceprintVector.size)
        assertEquals("张三", reloaded.first { it.id == "speaker-1" }.name)

        assertTrue(store.clearSelfVoiceprint())
        val afterClear = store.loadSpeakers()
        assertFalse(afterClear.first { it.isSelf }.enrolled)
        assertTrue(afterClear.first { it.isSelf }.voiceprintVector.isEmpty())
    }

    @Test
    fun stereoChannelSplitAssignsSelfOrSpeaker1() {
        val engine = SpeakerClusteringEngine()
        val selfTurn = engine.classifyStereoSplit(leftRms = 0.65f, rightRms = 0.12f)
        assertTrue(selfTurn.isSelf)
        assertEquals("me", selfTurn.speakerId)

        val otherTurn = engine.classifyStereoSplit(leftRms = 0.08f, rightRms = 0.58f)
        assertFalse(otherTurn.isSelf)
        assertEquals("speaker-1", otherTurn.speakerId)
    }

    @Test
    fun spatialAnchorOneEuroDeadzoneCraniumOffsetPoseHistoryAndLipVadLock() {
        val anchors = SpatialAnchorEngine()

        // Cranium-derived upper-chest offset places captions at y - 0.32m
        val (x0, y0, z0) = anchors.sphericalToBillboardPosition(azimuthDeg = 0f, elevationDeg = 0f, distanceM = 2.0f)
        assertEquals(0f, x0, 0.001f)
        assertEquals(-0.32f, y0, 0.001f)
        assertEquals(-2.0f, z0, 0.001f)

        // 2cm deadzone suppresses micro-jitter; larger moves pass through One-Euro filter smoothly
        val p1 = anchors.smoothAnchorPosition("speaker-1", Triple(0f, -0.32f, -1.70f), timestampMs = 1000L)
        val jitter = anchors.smoothAnchorPosition("speaker-1", Triple(0.01f, -0.32f, -1.70f), timestampMs = 1016L)
        assertEquals(p1, jitter)

        val moved = anchors.smoothAnchorPosition("speaker-1", Triple(0.60f, -0.32f, -1.70f), timestampMs = 1032L)
        assertTrue(moved.first > 0f && moved.first < 0.60f)

        // Exposure-time StagePoseHistory interpolation
        anchors.poseHistory.record(StagePoseSample(1_000_000L, Vector3(0f, 0f, 0f), Quat.identity(), yawDeg = 0f, pitchDeg = 0f))
        anchors.poseHistory.record(StagePoseSample(2_000_000L, Vector3(0f, 0f, 0f), Quat.identity(), yawDeg = 20f, pitchDeg = 4f))
        val midPose = anchors.poseHistory.atCapture(1_500_000L)
        assertNotNull(midPose)
        assertEquals(10f, midPose!!.yawDeg, 0.05f)
        assertEquals(2f, midPose.pitchDeg, 0.05f)

        // Cranium track registered at capture timestamp
        val craniumAnchor = anchors.anchorFromCraniumTrack(
            speakerId = "speaker-1",
            track = CraniumFaceTrack(
                faceTrackId = "face-1",
                craniumNormX = 0.5f,
                craniumNormY = 0.5f,
                craniumWidthNorm = 0.13f,
                jawOpenEnergy = 0.7f,
                confidence = 0.95f,
                captureTimestampNs = 1_500_000L,
            ),
        )
        assertEquals(10f, craniumAnchor.azimuthDeg, 0.2f)
        assertEquals("face-1", craniumAnchor.faceTrackId)

        // Lip-motion jawOpen <-> VAD cross-correlation locks speaker-1 to face-active
        for (i in 0..4) {
            val ts = 5000L + i * 100L
            val pulse = if (i % 2 == 0) 0.85f else 0.15f
            anchors.lipVadCorrelator.recordVad(VadTelemetry(active = pulse > 0.3f, energy = pulse, timestampMs = ts, activeSpeakerId = "speaker-1"))
            anchors.lipVadCorrelator.recordJawOpen("face-active", pulse, ts)
            anchors.lipVadCorrelator.recordJawOpen("face-silent", 0.01f, ts)
        }
        assertEquals("face-active", anchors.lipVadCorrelator.resolveLockedFaceTrack("speaker-1", nowMs = 5500L))

        // Radial Seat Map + Off-FOV detection at >= 32 degrees
        val seat3 = anchors.anchorFromRadialSeat(RadialSeatPreset.THREE_OCLOCK)
        val rightSpeaker = SpeakerProfile(id = "speaker-2", name = "Speaker 2", anchor = seat3)
        assertEquals(FovVisibility.OFF_FOV_RIGHT, anchors.projectSpeaker(rightSpeaker, viewerYawDeg = 0f).visibility)
        assertEquals(FovVisibility.IN_FOV, anchors.projectSpeaker(rightSpeaker, viewerYawDeg = 45f).visibility)

        val rightFace = NormalizedFaceBox(left = 0.65f, top = 0.25f, right = 0.85f, bottom = 0.50f)
        val faceAnchor = anchors.anchorFromFaceBox(rightFace, viewerYawDeg = 0f)
        assertTrue(faceAnchor.azimuthDeg > 15f)
        assertTrue(abs(faceAnchor.distanceM - 1.32f) < 0.35f)
    }
}
