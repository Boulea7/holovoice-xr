package dev.holovoice.xr.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R

/**
 * T17 — localized rendering of the stable SenseVoice emotion ids and non-speech event ids
 * produced by the T24 on-device engine (`laughter/applause/music/...`). The ids are the
 * protocol-stable vocabulary from `dev.holovoice.xr.asr.SenseVoiceTags`; this mapping is the
 * only place that turns them into user-facing bilingual copy. Unknown ids fall back to a generic
 * sound-event label so a newer engine never crashes the caption row.
 */
object CaptionEventLabels {

    val knownEventIds: List<String> = listOf(
        "laughter", "applause", "music", "cough", "cry", "breath", "audio_event", "other",
    )

    val knownEmotionIds: List<String> = listOf(
        "happy", "sad", "angry", "disgusted", "fearful", "surprised",
    )

    @StringRes
    fun eventLabelRes(id: String): Int = when (id.trim().lowercase()) {
        "laughter" -> R.string.event_laughter
        "applause" -> R.string.event_applause
        "music" -> R.string.event_music
        "cough" -> R.string.event_cough
        "cry" -> R.string.event_cry
        "breath" -> R.string.event_breath
        "audio_event" -> R.string.event_audio_event
        "other" -> R.string.event_other
        else -> R.string.event_audio_event
    }

    @StringRes
    fun emotionLabelRes(id: String): Int = when (id.trim().lowercase()) {
        "happy" -> R.string.emotion_happy
        "sad" -> R.string.emotion_sad
        "angry" -> R.string.emotion_angry
        "disgusted" -> R.string.emotion_disgusted
        "fearful" -> R.string.emotion_fearful
        "surprised" -> R.string.emotion_surprised
        else -> R.string.emotion_neutral
    }

    /** Emotions that are not worth a chip (neutral/unknown are rendered as plain text absence). */
    fun isDisplayableEmotion(id: String?): Boolean {
        val normalized = id?.trim()?.lowercase().orEmpty()
        return normalized in knownEmotionIds
    }
}

/**
 * Compact wrap-free row of event/emotion chips for a caption line. Used by the galgame frame and
 * the transcript rows; chips use the light glass/amber language from T12 (no colored 1px borders).
 */
@Composable
fun CaptionEventChips(
    events: List<String>,
    emotion: String?,
    modifier: Modifier = Modifier,
) {
    val displayEvents = events.filter { it.isNotBlank() }.distinct().take(6)
    val showEmotion = CaptionEventLabels.isDisplayableEmotion(emotion)
    if (displayEvents.isEmpty() && !showEmotion) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showEmotion && emotion != null) {
            EventChip(text = stringResource(CaptionEventLabels.emotionLabelRes(emotion)), accent = HoloVoiceTokens.SpeakerViolet)
        }
        displayEvents.forEach { id ->
            EventChip(text = stringResource(CaptionEventLabels.eventLabelRes(id)), accent = HoloVoiceTokens.AttentionAmber)
        }
    }
}

@Composable
private fun EventChip(text: String, accent: androidx.compose.ui.graphics.Color) {
    Text(
        text = text,
        style = HoloVoiceTokens.MetadataLabel,
        color = accent,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
            .background(HoloVoiceTokens.GlassSurfaceSubtle)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
