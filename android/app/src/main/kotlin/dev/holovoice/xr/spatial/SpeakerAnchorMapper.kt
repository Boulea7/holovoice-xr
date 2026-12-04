package dev.holovoice.xr.spatial

/**
 * T02 — deterministic registry of `speakerId <-> faceTrackId` anchor mappings for multi-person
 * Full Space captions.
 *
 * The camera/Lip-VAD layer resolves which face belongs to which speaker
 * ([LipMotionVadCorrelator.resolveAllLockedFaceTracks]); this registry keeps the mapping stable
 * across frames, expires mappings whose face/speaker has not been refreshed for [mappingTtlMs],
 * and enforces the hard product cap of [MAX_ANCHORED_CARDS] simultaneous anchored cards by
 * dropping the least-recently-seen mapping first.
 *
 * Pure Kotlin with an injected clock value so establishment, eviction, cap and active-switch
 * behaviour are fully JVM-testable. The UI renders one card per mapped/active interlocutor via
 * `StageCardPresentation`; the coordinator applies the per-speaker [SpatialAnchor3D] anchors.
 */
class SpeakerAnchorMapper(
    private val maxMappedSpeakers: Int = MAX_ANCHORED_CARDS,
    private val mappingTtlMs: Long = DEFAULT_MAPPING_TTL_MS,
) {
    data class Mapping(
        val speakerId: String,
        val faceTrackId: String,
        val lastSeenMs: Long,
        val score: Float = 0f,
    )

    // Insertion-ordered so cap eviction has a deterministic oldest tie-break.
    private val mappings = LinkedHashMap<String, Mapping>()

    /**
     * Merges one camera frame's resolution [resolved] (speakerId -> faceTrackId) into the
     * registry at [nowMs], then applies TTL eviction and the card cap.
     *
     * Speakers present in [resolved] are refreshed (and newly inserted); speakers absent from
     * the frame keep their last-seen time and age out via TTL. Returns the current mappings in
     * stable order (most-recently-active ordering is applied by the UI selector via lastSpoke).
     */
    fun update(
        resolved: Map<String, String>,
        nowMs: Long,
        scoreBySpeaker: Map<String, Float> = emptyMap(),
    ): List<Mapping> {
        for ((speakerId, faceTrackId) in resolved) {
            if (speakerId.isBlank() || faceTrackId.isBlank()) continue
            mappings[speakerId] = Mapping(
                speakerId = speakerId,
                faceTrackId = faceTrackId,
                lastSeenMs = nowMs,
                score = scoreBySpeaker[speakerId] ?: mappings[speakerId]?.score ?: 0f,
            )
        }

        val expired = mappings.entries
            .filter { nowMs - it.value.lastSeenMs > mappingTtlMs }
            .map { it.key }
        expired.forEach { mappings.remove(it) }

        while (mappings.size > maxMappedSpeakers.coerceAtLeast(1)) {
            val oldest = mappings.entries.minByOrNull { it.value.lastSeenMs }?.key ?: break
            mappings.remove(oldest)
        }
        return snapshot()
    }

    fun mappingFor(speakerId: String): Mapping? = mappings[speakerId]

    fun mappedSpeakerIds(): List<String> = mappings.values.map { it.speakerId }

    fun snapshot(): List<Mapping> = mappings.values.toList()

    fun clear() = mappings.clear()

    companion object {
        /** Hard cap for simultaneous person-anchored cards (T02 acceptance: 3–4). */
        const val MAX_ANCHORED_CARDS = 4

        /** A mapping with no fresh camera/Lip-VAD evidence for this long is dropped. */
        const val DEFAULT_MAPPING_TTL_MS = 6_000L
    }
}
