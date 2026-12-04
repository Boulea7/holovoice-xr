package dev.holovoice.xr.ui

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * Pure presentation selection for the Full Space person-anchored galgame cards (T01/T02).
 *
 * Every active interlocutor with at least one caption gets one rich anchored card. Each card
 * carries the live headline caption (partial takes precedence) plus the speaker's most recent
 * finalized turns as an on-card history backlog, so the galgame log lives next to the person
 * instead of only in the separate Dialogue mode drawer.
 *
 * The selection is deterministic and side-effect free so the mapping / cap / history rules are
 * covered by JVM unit tests. The spatial multi-card layout (T02) consumes the same model.
 */
object StageCardPresentation {
    const val MAX_STAGE_CARDS = 4
    const val HISTORY_TURNS_PER_CARD = 2

    data class SpeakerCard(
        val speakerId: String,
        val speakerName: String,
        val colorHex: String,
        val current: CaptionSegment?,
        /** Recent finalized turns for this speaker, chronological (oldest first), capped. */
        val history: List<CaptionSegment>,
        val lastSpokeMs: Long,
    )

    /**
     * Selects up to [maxCards] cards, most recently active speaker first.
     * [maxCards] is clamped to the hard product cap [MAX_STAGE_CARDS].
     */
    fun selectCards(
        state: HoloVoiceUiState,
        maxCards: Int = MAX_STAGE_CARDS,
        historyPerCard: Int = HISTORY_TURNS_PER_CARD,
    ): List<SpeakerCard> {
        val cardLimit = maxCards.coerceIn(1, MAX_STAGE_CARDS)
        val historyLimit = historyPerCard.coerceIn(0, 8)
        return state.activeInterlocutors
            .filter { state.latestCaptionForSpeaker(it.id) != null }
            .sortedByDescending { it.lastSpokeMs }
            .take(cardLimit)
            .map { speaker ->
                val current = state.latestCaptionForSpeaker(speaker.id)
                val history = if (historyLimit == 0) {
                    emptyList()
                } else {
                    state.segments
                        .filter { segment ->
                            segment.speakerId == speaker.id &&
                                segment.isFinal &&
                                segment.utteranceId != current?.utteranceId
                        }
                        .takeLast(historyLimit)
                }
                SpeakerCard(
                    speakerId = speaker.id,
                    speakerName = speaker.name,
                    colorHex = speaker.colorHex,
                    current = current,
                    history = history,
                    lastSpokeMs = speaker.lastSpokeMs,
                )
            }
    }
}
