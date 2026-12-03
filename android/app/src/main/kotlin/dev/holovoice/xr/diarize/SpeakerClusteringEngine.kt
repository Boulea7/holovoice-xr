package dev.holovoice.xr.diarize

import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Online 192-dim CAM++ speaker clustering, EMA centroid updating, 400ms flicker hysteresis,
 * minimum 1.0s clean-speech gate (prevents short-utterance `Speaker N` thrashing),
 * and dual-TX stereo L/R channel split.
 *
 * ZERO hardcoded demo personas (no Alice / Kenji / Mina).
 */
class SpeakerClusteringEngine(
    private val matchThreshold: Float = DEFAULT_MATCH_THRESHOLD,
    private val centroidEmaAlpha: Float = DEFAULT_CENTROID_EMA_ALPHA,
    private val minClusterSpeechMs: Long = DEFAULT_MIN_CLUSTER_SPEECH_MS,
    private val selfNearFieldBias: Float = DEFAULT_SELF_NEAR_FIELD_BIAS,
    private val flickerHysteresisMs: Long = DEFAULT_FLICKER_HYSTERESIS_MS,
) {
    companion object {
        const val SELF_SPEAKER_ID = "me"
        const val SELF_COLOR_HEX = "#38BDF8"
        const val EMBEDDING_DIM = 192
        const val DEFAULT_MATCH_THRESHOLD = 0.52f
        const val DEFAULT_CENTROID_EMA_ALPHA = 0.15f
        const val DEFAULT_MIN_CLUSTER_SPEECH_MS = 1000L
        const val DEFAULT_SELF_NEAR_FIELD_BIAS = 0.08f
        const val DEFAULT_FLICKER_HYSTERESIS_MS = 400L

        // Calm, color-blind-distinguishable Cloud Crystal speaker hues for dynamically discovered interlocutors
        val CANONICAL_PALETTE: List<String> = listOf(
            "#A78BFA", // Soft Violet
            "#34D399", // Mint Emerald
            "#F472B6", // Rose Petal
            "#F59E0B", // Amber Gold
            "#2DD4BF", // Teal Mist
            "#818CF8", // Periwinkle
            "#FB7185", // Coral Glow
        )

        fun defaultSelfSpeaker(): SpeakerProfile = SpeakerProfile(
            id = SELF_SPEAKER_ID,
            name = "Me",
            role = SpeakerRole.SELF,
            colorHex = SELF_COLOR_HEX,
            enrolled = false,
            confidence = 0.96f,
            anchor = SpatialAnchor3D(
                azimuthDeg = 0f,
                elevationDeg = -18f,
                distanceM = 1.25f,
                pinned = true,
                x = 0f,
                y = -0.38f,
                z = -1.25f,
                anchorSource = "self_dock",
            ),
        )

        fun l2Normalize(values: FloatArray): List<Float> {
            if (values.isEmpty()) return emptyList()
            var normSq = 0.0
            for (v in values) normSq += v.toDouble() * v.toDouble()
            if (normSq <= 1e-12) return emptyList()
            val inv = 1.0 / sqrt(normSq)
            return values.map { (it * inv).toFloat() }
        }

        fun l2Normalize(values: List<Float>): List<Float> {
            if (values.isEmpty()) return emptyList()
            var normSq = 0.0
            for (v in values) normSq += v.toDouble() * v.toDouble()
            if (normSq <= 1e-12) return emptyList()
            val inv = 1.0 / sqrt(normSq)
            return values.map { (it * inv).toFloat() }
        }

        /**
         * Computes an L2-normalized centroid from one or more 192-dim CAM++ voiceprint vectors.
         */
        fun averageAndNormalizeEmbeddings(embeddings: List<List<Float>>): List<Float> {
            val valid = embeddings.filter { it.isNotEmpty() }
            if (valid.isEmpty()) return emptyList()
            val dim = valid.first().size
            val compatible = valid.filter { it.size == dim }
            if (compatible.isEmpty()) return emptyList()
            val sum = DoubleArray(dim)
            for (vec in compatible) {
                val unit = l2Normalize(vec)
                if (unit.size == dim) {
                    for (i in 0 until dim) sum[i] += unit[i].toDouble()
                }
            }
            var normSq = 0.0
            for (v in sum) normSq += v * v
            if (normSq <= 1e-12) return emptyList()
            val inv = 1.0 / sqrt(normSq)
            return sum.map { (it * inv).toFloat() }
        }

        /**
         * Exponential moving average centroid update with unit-sphere L2 re-normalization.
         */
        fun emaUpdateCentroid(
            current: List<Float>,
            incoming: List<Float>,
            alpha: Float = DEFAULT_CENTROID_EMA_ALPHA,
        ): List<Float> {
            if (current.isEmpty()) return l2Normalize(incoming)
            if (incoming.isEmpty() || current.size != incoming.size) return current
            val clampedAlpha = alpha.coerceIn(0.01f, 0.5f)
            val blended = FloatArray(current.size) { i ->
                (1f - clampedAlpha) * current[i] + clampedAlpha * incoming[i]
            }
            return l2Normalize(blended)
        }
    }

    data class ClassificationResult(
        val speakerId: String,
        val speakerName: String,
        val confidence: Float,
        val isSelf: Boolean,
        val heldByHysteresis: Boolean = false,
        val createdNewSpeaker: Boolean = false,
        val updatedCentroid: List<Float>? = null,
        val shortUtteranceGated: Boolean = false,
    )

    private var lastCommittedSpeakerId: String? = null
    private var lastSwitchTimestampMs: Long = Long.MIN_VALUE / 4

    fun colorForSpeaker(speakerId: String, existingIndex: Int): String {
        if (speakerId.equals(SELF_SPEAKER_ID, ignoreCase = true)) return SELF_COLOR_HEX
        val safeIdx = abs(existingIndex) % CANONICAL_PALETTE.size
        return CANONICAL_PALETTE[safeIdx]
    }

    fun cosineSimilarity(a: List<Float>, b: List<Float>): Float {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom <= 1e-9) 0f else (dot / denom).toFloat().coerceIn(-1f, 1f)
    }

    /**
     * Optional dual-TX USB stereo L/R channel split:
     * compares left (host headset mic / Self) vs right (interlocutor wireless TX) RMS energy.
     */
    fun classifyStereoSplit(
        leftRms: Float,
        rightRms: Float,
        fallbackInterlocutorId: String = "speaker-1",
        fallbackInterlocutorName: String = "Speaker 1",
    ): ClassificationResult {
        val ratio = leftRms / (leftRms + rightRms + 1e-5f)
        return if (ratio >= 0.56f) {
            ClassificationResult(
                speakerId = SELF_SPEAKER_ID,
                speakerName = "Me",
                confidence = (0.75f + (ratio - 0.56f) * 0.5f).coerceIn(0.75f, 0.99f),
                isSelf = true,
            )
        } else {
            ClassificationResult(
                speakerId = fallbackInterlocutorId,
                speakerName = fallbackInterlocutorName,
                confidence = (0.75f + (0.56f - ratio) * 0.5f).coerceIn(0.75f, 0.99f),
                isSelf = false,
            )
        }
    }

    /**
     * Classifies an incoming 192-dim CAM++ speaker embedding against known centroids:
     * - Cosine similarity match threshold = 0.52 (default)
     * - Near-field bias (+0.08) for enrolled wearer `"me"` when RMS is high
     * - Minimum clean-speech duration gate (`>= 1000ms`): utterances < 1.0s NEVER mutate centroids
     *   and NEVER spawn new `Speaker N` profiles (zero short-utterance thrashing!)
     * - EMA centroid update (`alpha = 0.15`) on matched interlocutors when `speechDurationMs >= 1000ms`
     *   (wearer `"me"` centroid stays locked to enrolled voiceprint unless explicitly re-enrolled)
     * - 400ms speaker flicker hysteresis
     */
    fun classifyEmbedding(
        embedding: List<Float>,
        nearFieldRms: Float,
        speakers: List<SpeakerProfile>,
        timestampMs: Long,
        speechDurationMs: Long = DEFAULT_MIN_CLUSTER_SPEECH_MS,
    ): ClassificationResult {
        val normalized = l2Normalize(embedding)
        val allowClusterMutation = speechDurationMs >= minClusterSpeechMs

        var bestSpeaker: SpeakerProfile? = null
        var bestScore = -1f

        if (normalized.isNotEmpty()) {
            for (speaker in speakers) {
                if (speaker.voiceprintVector.size != normalized.size) continue
                var score = cosineSimilarity(normalized, speaker.voiceprintVector)
                if (speaker.isSelf && speaker.enrolled && nearFieldRms >= 0.14f) {
                    score = (score + selfNearFieldBias).coerceAtMost(0.99f)
                }
                if (score > bestScore) {
                    bestScore = score
                    bestSpeaker = speaker
                }
            }
        }

        val candidateId: String
        val candidateName: String
        val candidateIsSelf: Boolean
        val createdNew: Boolean
        val confidence: Float
        val updatedCentroid: List<Float>?
        val shortGated: Boolean

        if (bestSpeaker != null && bestScore >= matchThreshold) {
            candidateId = bestSpeaker.id
            candidateName = bestSpeaker.name
            candidateIsSelf = bestSpeaker.isSelf
            createdNew = false
            confidence = bestScore.coerceIn(0.50f, 0.99f)
            // Keep enrolled wearer "me" centroid anchored; EMA-refine interlocutors on clean >= 1.0s speech
            updatedCentroid = if (allowClusterMutation && !bestSpeaker.isSelf && normalized.isNotEmpty()) {
                emaUpdateCentroid(bestSpeaker.voiceprintVector, normalized, centroidEmaAlpha)
            } else {
                null
            }
            shortGated = !allowClusterMutation
        } else if (!allowClusterMutation) {
            // Short utterance (< 1.0s) without a strong match: NEVER spawn a spurious Speaker N!
            val fallbackSpeaker = speakers.firstOrNull { it.id == lastCommittedSpeakerId }
                ?: speakers.lastOrNull { !it.isSelf }
            if (fallbackSpeaker != null) {
                candidateId = fallbackSpeaker.id
                candidateName = fallbackSpeaker.name
                candidateIsSelf = fallbackSpeaker.isSelf
            } else {
                candidateId = "speaker-1"
                candidateName = "Speaker 1"
                candidateIsSelf = false
            }
            createdNew = false
            confidence = bestScore.coerceIn(0.45f, 0.72f)
            updatedCentroid = null
            shortGated = true
        } else {
            // Clean >= 1.0s speech from a genuinely new voice -> spawn Speaker N with 192-dim centroid
            val nextNum = nextInterlocutorNumber(speakers)
            candidateId = "speaker-$nextNum"
            candidateName = "Speaker $nextNum"
            candidateIsSelf = false
            createdNew = true
            confidence = 0.78f
            updatedCentroid = normalized.takeIf { it.isNotEmpty() }
            shortGated = false
        }

        val previousId = lastCommittedSpeakerId
        if (
            previousId != null &&
            previousId != candidateId &&
            (timestampMs - lastSwitchTimestampMs) < flickerHysteresisMs
        ) {
            val prevSpeaker = speakers.firstOrNull { it.id == previousId }
            return ClassificationResult(
                speakerId = previousId,
                speakerName = prevSpeaker?.name ?: previousId,
                confidence = confidence,
                isSelf = prevSpeaker?.isSelf ?: (previousId == SELF_SPEAKER_ID),
                heldByHysteresis = true,
                createdNewSpeaker = false,
                updatedCentroid = null,
                shortUtteranceGated = shortGated,
            )
        }

        lastCommittedSpeakerId = candidateId
        lastSwitchTimestampMs = timestampMs
        return ClassificationResult(
            speakerId = candidateId,
            speakerName = candidateName,
            confidence = confidence,
            isSelf = candidateIsSelf,
            heldByHysteresis = false,
            createdNewSpeaker = createdNew,
            updatedCentroid = updatedCentroid,
            shortUtteranceGated = shortGated,
        )
    }

    private fun nextInterlocutorNumber(speakers: List<SpeakerProfile>): Int {
        val existingIds = speakers.map { it.id.lowercase() }.toSet()
        var n = 1
        while ("speaker-$n" in existingIds) {
            n++
        }
        return n
    }

    fun resetHysteresis() {
        lastCommittedSpeakerId = null
        lastSwitchTimestampMs = Long.MIN_VALUE / 4
    }
}
