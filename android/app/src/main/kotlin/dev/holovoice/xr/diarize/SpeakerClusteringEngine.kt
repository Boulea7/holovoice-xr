package dev.holovoice.xr.diarize

import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin online speaker diarization, color allocation, 400ms flicker hysteresis,
 * dual-TX stereo L/R channel splitting, and 3-second voiceprint enrollment engine.
 */
class SpeakerClusteringEngine(
    private val matchThreshold: Float = 0.72f,
    private val selfNearFieldBias: Float = 0.08f,
    private val flickerHysteresisMs: Long = 400L,
) {
    companion object {
        const val SELF_SPEAKER_ID = "me"
        const val SELF_COLOR_HEX = "#38BDF8"

        // Calm, color-blind-distinguishable Cloud Crystal speaker hues aligned with holovoice-daemon (#40)
        val CANONICAL_PALETTE: List<String> = listOf(
            "#A78BFA", // Alice (Soft Violet)
            "#34D399", // Kenji (Mint Emerald)
            "#F472B6", // Mina (Rose Petal)
            "#F59E0B", // Amber Gold
            "#2DD4BF", // Teal Mist
            "#818CF8", // Periwinkle
            "#FB7185", // Coral Glow
        )

        val CANONICAL_SPEAKER_COLORS: Map<String, String> = mapOf(
            "me" to SELF_COLOR_HEX,
            "alice" to "#A78BFA",
            "kenji" to "#34D399",
            "mina" to "#F472B6",
        )

        fun defaultCanonicalSpeakers(): List<SpeakerProfile> = listOf(
            SpeakerProfile(
                id = "me",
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
                ),
            ),
            SpeakerProfile(
                id = "alice",
                name = "Alice",
                role = SpeakerRole.INTERLOCUTOR,
                colorHex = "#A78BFA",
                enrolled = true,
                confidence = 0.94f,
                anchor = SpatialAnchor3D(
                    azimuthDeg = -24f,
                    elevationDeg = -4f,
                    distanceM = 1.70f,
                    pinned = false,
                    x = -0.69f,
                    y = -0.35f,
                    z = -1.55f,
                ),
            ),
            SpeakerProfile(
                id = "kenji",
                name = "Kenji",
                role = SpeakerRole.INTERLOCUTOR,
                colorHex = "#34D399",
                enrolled = true,
                confidence = 0.91f,
                anchor = SpatialAnchor3D(
                    azimuthDeg = 14f,
                    elevationDeg = -3f,
                    distanceM = 1.85f,
                    pinned = false,
                    x = 0.45f,
                    y = -0.35f,
                    z = -1.79f,
                ),
            ),
            SpeakerProfile(
                id = "mina",
                name = "Mina",
                role = SpeakerRole.INTERLOCUTOR,
                colorHex = "#F472B6",
                enrolled = true,
                confidence = 0.93f,
                anchor = SpatialAnchor3D(
                    azimuthDeg = 42f,
                    elevationDeg = -5f,
                    distanceM = 1.95f,
                    pinned = false,
                    x = 1.30f,
                    y = -0.35f,
                    z = -1.45f,
                ),
            ),
        )
    }

    data class ClassificationResult(
        val speakerId: String,
        val confidence: Float,
        val isSelf: Boolean,
        val heldByHysteresis: Boolean = false,
        val createdNewSpeaker: Boolean = false,
    )

    private var lastCommittedSpeakerId: String? = null
    private var lastSwitchTimestampMs: Long = Long.MIN_VALUE / 4

    fun colorForSpeaker(speakerId: String, existingIndex: Int): String {
        CANONICAL_SPEAKER_COLORS[speakerId.lowercase()]?.let { return it }
        if (speakerId.lowercase() == SELF_SPEAKER_ID) return SELF_COLOR_HEX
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
     * Extracts a deterministic 16-dim normalized acoustic signature from PCM16 mono samples
     * (sub-band spectral energy + zero-crossing rhythm) for lightweight on-device voiceprint matching.
     */
    fun extractVoiceprintEmbedding(pcm16Samples: ShortArray, sampleRateHz: Int = 16000): List<Float> {
        val dims = 16
        if (pcm16Samples.isEmpty()) return List(dims) { if (it == 0) 1f else 0f }

        val bands = DoubleArray(dims)
        val n = pcm16Samples.size
        val step = (n / 512).coerceAtLeast(1)
        var zeroCrossings = 0
        var prev = pcm16Samples[0].toInt()
        var energySum = 0.0
        var count = 0

        for (i in 0 until n step step) {
            val v = pcm16Samples[i].toDouble() / 32768.0
            energySum += v * v
            val cur = pcm16Samples[i].toInt()
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) {
                zeroCrossings++
            }
            prev = cur

            // Lightweight Goertzel-style phase projection across 14 vocal frequency bins (120Hz..3600Hz)
            val t = i.toDouble() / sampleRateHz.coerceAtLeast(8000)
            for (b in 0 until 14) {
                val freq = 120.0 + b * 255.0
                val phase = 2.0 * Math.PI * freq * t
                bands[b] += abs(v * cos(phase)) + abs(v * sin(phase)) * 0.5
            }
            count++
        }

        val rms = sqrt(energySum / count.coerceAtLeast(1))
        val zcr = zeroCrossings.toDouble() / count.coerceAtLeast(1)
        bands[14] = rms * 4.0
        bands[15] = zcr * 2.5

        var norm = 0.0
        for (v in bands) norm += v * v
        val invNorm = if (norm <= 1e-12) 1.0 else 1.0 / sqrt(norm)
        return bands.map { (it * invNorm).toFloat() }
    }

    /**
     * Optional dual-TX USB stereo L/R channel split:
     * compares left (host headset mic / Self) vs right (interlocutor wireless TX) RMS energy.
     */
    fun classifyStereoSplit(
        leftRms: Float,
        rightRms: Float,
        fallbackInterlocutorId: String = "alice",
    ): ClassificationResult {
        val ratio = leftRms / (leftRms + rightRms + 1e-5f)
        return if (ratio >= 0.56f) {
            ClassificationResult(
                speakerId = SELF_SPEAKER_ID,
                confidence = (0.75f + (ratio - 0.56f) * 0.5f).coerceIn(0.75f, 0.99f),
                isSelf = true,
            )
        } else {
            ClassificationResult(
                speakerId = fallbackInterlocutorId,
                confidence = (0.75f + (0.56f - ratio) * 0.5f).coerceIn(0.75f, 0.99f),
                isSelf = false,
            )
        }
    }

    /**
     * Classifies an incoming vocal embedding against known speakers with near-field Self bias
     * and 400ms speaker flicker hysteresis so rapid crosstalk doesn't jump spatial captions.
     */
    fun classifyEmbedding(
        embedding: List<Float>,
        nearFieldRms: Float,
        speakers: List<SpeakerProfile>,
        timestampMs: Long,
    ): ClassificationResult {
        var bestSpeaker: SpeakerProfile? = null
        var bestScore = -1f

        for (speaker in speakers) {
            if (speaker.voiceprintVector.isEmpty()) continue
            var score = cosineSimilarity(embedding, speaker.voiceprintVector)
            if (speaker.isSelf && speaker.enrolled && nearFieldRms >= 0.14f) {
                score = (score + selfNearFieldBias).coerceAtMost(0.99f)
            }
            if (score > bestScore) {
                bestScore = score
                bestSpeaker = speaker
            }
        }

        val candidateId: String
        val candidateIsSelf: Boolean
        val createdNew: Boolean
        val confidence: Float

        if (bestSpeaker != null && bestScore >= matchThreshold) {
            candidateId = bestSpeaker.id
            candidateIsSelf = bestSpeaker.isSelf
            createdNew = false
            confidence = bestScore.coerceIn(0.5f, 0.99f)
        } else {
            val nextNum = speakers.count { !it.isSelf } + 1
            candidateId = "speaker-$nextNum"
            candidateIsSelf = false
            createdNew = true
            confidence = 0.70f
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
                confidence = confidence,
                isSelf = prevSpeaker?.isSelf ?: (previousId == SELF_SPEAKER_ID),
                heldByHysteresis = true,
                createdNewSpeaker = false,
            )
        }

        lastCommittedSpeakerId = candidateId
        lastSwitchTimestampMs = timestampMs
        return ClassificationResult(
            speakerId = candidateId,
            confidence = confidence,
            isSelf = candidateIsSelf,
            heldByHysteresis = false,
            createdNewSpeaker = createdNew,
        )
    }

    fun resetHysteresis() {
        lastCommittedSpeakerId = null
        lastSwitchTimestampMs = Long.MIN_VALUE / 4
    }
}
