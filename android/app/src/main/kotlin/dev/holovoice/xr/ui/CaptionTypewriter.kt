package dev.holovoice.xr.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import dev.holovoice.xr.model.CaptionSegment
import kotlinx.coroutines.delay

/**
 * Deterministic character-by-character reveal for galgame-style caption cards.
 *
 * The logic is pure Kotlin (no Compose/Android dependencies in the state transitions) so the
 * reveal timing and utterance chase behaviour are covered by JVM unit tests.
 *
 * Behaviour required by T01:
 * - Streaming partials extend the same utterance text (ASR prefix growth): the reveal cursor
 *   keeps its position and chases the growing target, so live text appears character by
 *   character instead of the whole partial at once.
 * - A finalized segment keeps the same utterance id and target; the cursor continues the
 *   typewriter reveal until the whole locked line is shown (the final typewriter is retained).
 * - A new utterance resets the cursor and shows its first character immediately.
 */
class CaptionTypewriter(
    private val charsPerTick: Int = DEFAULT_CHARS_PER_TICK,
    private val initialChars: Int = INITIAL_CHARS,
) {
    var utteranceId: String? = null
        private set

    var targetText: String = ""
        private set

    var revealedChars: Int = 0
        private set

    val isFinished: Boolean
        get() = revealedChars >= targetText.length

    /**
     * Binds the current caption text for [utteranceId]. Safe to call on every recomposition;
     * only an utterance change or a changed target moves the cursor state.
     */
    fun bind(utteranceId: String?, text: String) {
        val id = utteranceId.orEmpty()
        if (id != this.utteranceId) {
            this.utteranceId = id
            targetText = text
            revealedChars = if (text.isEmpty()) 0 else minOf(initialChars.coerceAtLeast(1), text.length)
            return
        }
        if (text == targetText) return
        // Normal partial updates are prefix extensions; a decoder correction may replace the tail.
        targetText = text
        if (revealedChars > text.length) revealedChars = text.length
    }

    /** Advances the reveal by one tick; returns the new revealed character count. */
    fun tick(): Int {
        val step = charsPerTick.coerceAtLeast(1)
        if (revealedChars < targetText.length) {
            revealedChars = minOf(targetText.length, revealedChars + step)
        }
        return revealedChars
    }

    /** Reveals the whole target immediately (T11 reduce-motion accessibility mode). */
    fun revealAll(): Int {
        revealedChars = targetText.length
        return revealedChars
    }

    /** The text currently visible (never more than the target). */
    fun displayedText(): String = targetText.take(revealedChars)

    fun reset() {
        utteranceId = null
        targetText = ""
        revealedChars = 0
    }

    companion object {
        const val DEFAULT_CHARS_PER_TICK = 2
        const val INITIAL_CHARS = 1
        const val TICK_INTERVAL_MS = 28L
    }
}

/**
 * Owns a [CaptionTypewriter] for the currently displayed caption and drives the reveal clock.
 *
 * The clock effect is keyed by utterance id and final flag only, so streaming text updates do
 * not restart the reveal. While a line is streaming the loop keeps chasing a growing target;
 * once the caption is final the loop stops as soon as the typewriter has revealed the full line.
 * When [reduceMotion] is set the full text is shown immediately (accessibility preference).
 */
@Composable
fun rememberCaptionReveal(caption: CaptionSegment?, reduceMotion: Boolean = false): CaptionTypewriter {
    val typewriter = remember(caption?.utteranceId) { CaptionTypewriter() }
    typewriter.bind(caption?.utteranceId, caption?.text.orEmpty())
    LaunchedEffect(typewriter, caption?.utteranceId, caption?.isFinal, reduceMotion) {
        if (caption == null) return@LaunchedEffect
        if (reduceMotion) {
            typewriter.revealAll()
            return@LaunchedEffect
        }
        while (true) {
            typewriter.tick()
            if (caption.isFinal && typewriter.isFinished) break
            delay(CaptionTypewriter.TICK_INTERVAL_MS)
        }
    }
    return typewriter
}
