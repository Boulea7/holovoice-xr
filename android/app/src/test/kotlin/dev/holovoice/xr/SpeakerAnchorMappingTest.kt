package dev.holovoice.xr

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.VadTelemetry
import dev.holovoice.xr.spatial.SpatialAnchorEngine
import dev.holovoice.xr.spatial.SpeakerAnchorMapper
import dev.holovoice.xr.state.CaptionStateMachine
import dev.holovoice.xr.ui.StageCardPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T02 — multi-speaker to face-anchor mapping and multi-card same-screen selection:
 * - LipMotionVadCorrelator resolves distinct face tracks per speaker with mutual exclusion.
 * - SpeakerAnchorMapper establishes mappings, evicts stale ones by TTL and caps at 4 with
 *   least-recently-seen eviction and active-switch re-entry.
 * - The state machine + projection + StageCardPresentation pipeline yields one positioned card
 *   per tracked interlocutor.
 */
class SpeakerAnchorMappingTest {

    @Test
    fun correlatorMapsTwoSpeakersToDistinctActiveFaces() {
        val corr = SpatialAnchorEngine().lipVadCorrelator
        val t0 = 10_000L
        val patternA = floatArrayOf(0.9f, 0.1f, 0.9f, 0.1f, 0.9f, 0.1f, 0.9f)
        val patternB = floatArrayOf(0.1f, 0.9f, 0.1f, 0.9f, 0.1f, 0.9f, 0.1f)
        for (i in patternA.indices) {
            val ts = t0 + i * 100L
            corr.recordVad(VadTelemetry(active = true, energy = patternA[i], timestampMs = ts, activeSpeakerId = "speaker-1"))
            corr.recordVad(VadTelemetry(active = true, energy = patternB[i], timestampMs = ts, activeSpeakerId = "speaker-2"))
            corr.recordJawOpen("face-a", patternA[i], ts)
            corr.recordJawOpen("face-b", patternB[i], ts)
            corr.recordJawOpen("face-silent", 0.02f, ts)
        }

        val map = corr.resolveAllLockedFaceTracks(
            speakerIds = listOf("speaker-1", "speaker-2"),
            nowMs = t0 + 700L,
        )
        assertEquals("face-a", map["speaker-1"])
        assertEquals("face-b", map["speaker-2"])
        assertEquals(2, map.values.distinct().size)
        // The legacy single-speaker lookup stays consistent with the multi resolution.
        assertEquals("face-a", corr.resolveLockedFaceTrack("speaker-1", nowMs = t0 + 700L))
    }

    @Test
    fun correlatorAssignsOneFaceToOnlyOneSpeakerUnderCrosstalk() {
        val corr = SpatialAnchorEngine().lipVadCorrelator
        val t0 = 20_000L
        val pulse = floatArrayOf(0.85f, 0.15f, 0.85f, 0.15f, 0.85f)
        for (i in pulse.indices) {
            val ts = t0 + i * 100L
            // Both speaker VAD streams share the same lip-sync pattern (crosstalk / one visible face).
            corr.recordVad(VadTelemetry(active = true, energy = pulse[i], timestampMs = ts, activeSpeakerId = "speaker-1"))
            corr.recordVad(VadTelemetry(active = true, energy = pulse[i], timestampMs = ts, activeSpeakerId = "speaker-2"))
            corr.recordJawOpen("face-only", pulse[i], ts)
        }

        val map = corr.resolveAllLockedFaceTracks(
            speakerIds = listOf("speaker-1", "speaker-2"),
            nowMs = t0 + 500L,
        )
        // Mutual exclusion: the single face is assigned to exactly one speaker.
        assertEquals(1, map.size)
        assertEquals(1, map.values.distinct().size)
        assertTrue(map.containsKey("speaker-1") || map.containsKey("speaker-2"))
    }

    @Test
    fun mapperEstablishesMappingsAndEvictsStaleOnesByTtl() {
        val mapper = SpeakerAnchorMapper(mappingTtlMs = 6_000L)
        assertTrue(mapper.mappedSpeakerIds().isEmpty())

        mapper.update(mapOf("s1" to "face-1"), nowMs = 1_000L)
        assertEquals(listOf("s1"), mapper.mappedSpeakerIds())
        assertEquals("face-1", mapper.mappingFor("s1")?.faceTrackId)

        mapper.update(mapOf("s2" to "face-2"), nowMs = 2_000L)
        assertEquals(listOf("s1", "s2"), mapper.mappedSpeakerIds())

        // At 7_001ms s1 (last seen 1_000) is past the TTL; s2 (last seen 2_000) survives.
        val after = mapper.update(emptyMap(), nowMs = 7_001L)
        assertEquals(listOf("s2"), after.map { it.speakerId })
        assertNull(mapper.mappingFor("s1"))
        assertEquals("face-2", mapper.mappingFor("s2")?.faceTrackId)
    }

    @Test
    fun mapperCapsAtFourAndEvictsLeastRecentlySeenOnActiveSwitch() {
        val mapper = SpeakerAnchorMapper() // default cap 4, TTL 6s
        assertEquals(4, SpeakerAnchorMapper.MAX_ANCHORED_CARDS)

        // Five speakers resolved in one frame: cap keeps four; deterministic insertion tie-break
        // drops the first mapping.
        val five = linkedMapOf(
            "s1" to "f1", "s2" to "f2", "s3" to "f3", "s4" to "f4", "s5" to "f5",
        )
        val snapshot = mapper.update(five, nowMs = 1_000L)
        assertEquals(4, snapshot.size)
        assertEquals(listOf("s2", "s3", "s4", "s5"), snapshot.map { it.speakerId })

        // Active switch: s1 speaks again with a fresh track at t=3000 and re-enters; the
        // least-recently-seen retained mapping (s2, last seen at 1000) is evicted.
        val switched = mapper.update(mapOf("s1" to "f1b"), nowMs = 3_000L)
        assertEquals(listOf("s3", "s4", "s5", "s1"), switched.map { it.speakerId })
        assertEquals("f1b", mapper.mappingFor("s1")?.faceTrackId)
    }

    @Test
    fun mapperIgnoresBlankBindingsAndClears() {
        val mapper = SpeakerAnchorMapper()
        mapper.update(mapOf("" to "f", "s1" to ""), nowMs = 1L)
        assertTrue(mapper.mappedSpeakerIds().isEmpty())

        mapper.update(mapOf("s1" to "f1"), nowMs = 2L)
        assertEquals(1, mapper.snapshot().size)
        mapper.clear()
        assertTrue(mapper.snapshot().isEmpty())
    }

    @Test
    fun multipleTrackedSpeakersProduceDistinctProjectedCardsForFullStage() {
        val machine = CaptionStateMachine()
        var state = machine.initialState()
        val turns = listOf(
            CaptionSegment(id = "a", utteranceId = "ua", speakerId = "s1", speakerName = "A",
                isSelf = false, text = "one", isFinal = true, startMs = 0L, endMs = 100L),
            CaptionSegment(id = "b", utteranceId = "ub", speakerId = "s2", speakerName = "B",
                isSelf = false, text = "two", isFinal = true, startMs = 100L, endMs = 200L),
            CaptionSegment(id = "c", utteranceId = "uc", speakerId = "s3", speakerName = "C",
                isSelf = false, text = "three", isFinal = true, startMs = 200L, endMs = 300L),
        )
        state = turns.fold(state) { current, segment -> machine.ingestCaption(current, segment) }

        // Coordinator-style per-speaker cranium anchors at distinct azimuths.
        state = machine.applyTrackedFaceAnchor(
            state, "s1", SpatialAnchor3D(azimuthDeg = -26f, elevationDeg = -4f, distanceM = 1.65f, faceTrackId = "face-1"),
            faceTrackId = "face-1",
        )
        state = machine.applyTrackedFaceAnchor(
            state, "s2", SpatialAnchor3D(azimuthDeg = 0f, elevationDeg = -4f, distanceM = 1.65f, faceTrackId = "face-2"),
            faceTrackId = "face-2",
        )
        state = machine.applyTrackedFaceAnchor(
            state, "s3", SpatialAnchor3D(azimuthDeg = 26f, elevationDeg = -4f, distanceM = 1.65f, faceTrackId = "face-3"),
            faceTrackId = "face-3",
        )

        val cards = StageCardPresentation.selectCards(state)
        assertEquals(3, cards.size)
        val normalizedX = cards.map { state.projections[it.speakerId]!!.normalizedX }
        assertEquals(3, normalizedX.distinct().size)
        // Left speaker projects to the left of centre, right speaker to the right.
        assertTrue(state.projections["s1"]!!.normalizedX < 0.5f)
        assertTrue(state.projections["s3"]!!.normalizedX > 0.5f)
        assertEquals(dev.holovoice.xr.model.FovVisibility.IN_FOV, state.projections["s2"]!!.visibility)
    }
}
