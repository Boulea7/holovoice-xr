package dev.holovoice.xr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.QuickReplyChoice
import dev.holovoice.xr.state.HoloVoiceUiState
import kotlinx.coroutines.delay

/**
 * Mode 2 — Galgame / Visual Novel MR Mode:
 * - Theatrical translucent Cloud Crystal bottom-arc dialogue frame with glowing speaker crest
 * - Smooth typewriter/streaming text flow + optional bilingual subtitle line
 * - Interactive quick-reply / choice memory buttons (>= 60dp hit targets, >= 16dp gaps)
 * - Toggleable Scene Backlog overlay (CE-011 lifecycle)
 */
@Composable
fun GalgameNovelModeView(
    state: HoloVoiceUiState,
    onSelectQuickReply: (QuickReplyChoice) -> Unit,
    onToggleBacklog: () -> Unit,
) {
    val activeCaption = state.headlineCaption
    val activeSpeaker = state.speakers.firstOrNull { it.id == activeCaption?.speakerId }
    val crestColor = HoloVoiceTokens.parseSpeakerColor(
        activeSpeaker?.colorHex ?: if (activeCaption?.isSelf == true) "#38BDF8" else "#A78BFA",
    )

    // Smooth typewriter reveal for finalized dialogue lines (partials stream instantaneously)
    val fullText = activeCaption?.text.orEmpty()
    var revealedChars by remember(activeCaption?.utteranceId, activeCaption?.isFinal) {
        mutableIntStateOf(if (activeCaption?.isFinal == true) 0 else fullText.length)
    }
    LaunchedEffect(activeCaption?.utteranceId, fullText, activeCaption?.isFinal) {
        if (activeCaption?.isFinal != true) {
            revealedChars = fullText.length
            return@LaunchedEffect
        }
        var current = revealedChars.coerceAtMost(fullText.length)
        while (current < fullText.length) {
            current = (current + 3).coerceAtMost(fullText.length)
            revealedChars = current
            delay(18L)
        }
    }
    val displayedText = if (fullText.isEmpty()) {
        "Listening to the room… speak naturally or choose a quick reply below."
    } else {
        fullText.take(revealedChars.coerceAtLeast(1))
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top choice / quick-reply memory bar + Scene Backlog toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.galgame_quick_replies),
                        style = HoloVoiceTokens.NameplateLabel,
                        color = HoloVoiceTokens.TextSecondary,
                    )
                    if (state.rememberedQuickReplies.isNotEmpty()) {
                        Text(
                            text = "Recent memory: ${state.rememberedQuickReplies.take(3).joinToString(" · ")}",
                            style = HoloVoiceTokens.MetadataLabel,
                            color = HoloVoiceTokens.TextMetadata,
                            maxLines = 1,
                        )
                    }
                }

                Button(
                    onClick = onToggleBacklog,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    leadingIcon = {
                        SpatialGlyph(iconRes = R.drawable.ic_hv_transcript)
                    },
                ) {
                    Text(
                        text = stringResource(
                            if (state.galgameBacklogOpen) R.string.galgame_hide_backlog
                            else R.string.galgame_backlog,
                        ) + " (${state.segments.size})",
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }

            // Middle: Either Scene Backlog drawer OR interactive Visual Novel choice cards
            if (state.galgameBacklogOpen) {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = HoloVoiceTokens.GapMin)
                        .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                        .background(HoloVoiceTokens.GlassSurfaceElevated)
                        .border(1.dp, HoloVoiceTokens.GlassBorder, RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                ) {
                    items(state.segments.asReversed(), key = { it.id }) { seg ->
                        val sp = state.speakers.firstOrNull { it.id == seg.speakerId }
                        val spColor = HoloVoiceTokens.parseSpeakerColor(sp?.colorHex ?: "#A78BFA")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(spColor),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = seg.speakerName,
                                        style = HoloVoiceTokens.NameplateLabel,
                                        color = spColor,
                                    )
                                    Text(
                                        text = TranscriptFormatter.formatShortClock(seg.startMs),
                                        style = HoloVoiceTokens.MetadataLabel,
                                        color = HoloVoiceTokens.TextMetadata,
                                    )
                                }
                                Text(
                                    text = seg.text,
                                    style = HoloVoiceTokens.TranslationBody,
                                    color = HoloVoiceTokens.TextPrimary,
                                )
                                if (state.providerConfig.bilingualEnabled && !seg.translation.isNullOrBlank()) {
                                    Text(
                                        text = seg.translation,
                                        style = HoloVoiceTokens.MetadataLabel,
                                        color = HoloVoiceTokens.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Quick-reply choice buttons spaced >= 16dp with >= 60dp height
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = HoloVoiceTokens.GapMin),
                    horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.quickReplyChoices.forEach { choice ->
                        Button(
                            onClick = { onSelectQuickReply(choice) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Regular,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HoloVoiceTokens.GlassSurfaceElevated,
                                contentColor = HoloVoiceTokens.TextPrimary,
                            ),
                        ) {
                            Text(
                                text = choice.label,
                                style = HoloVoiceTokens.NameplateLabel,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Bottom-arc Theatrical Cloud Crystal Dialogue Frame with Glowing Speaker Crest
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 24.dp, bottomEnd = 24.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                crestColor.copy(alpha = 0.22f),
                                HoloVoiceTokens.GlassGalgameArc,
                            ),
                        ),
                    )
                    .border(
                        width = 1.5.dp,
                        color = crestColor.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 24.dp, bottomEnd = 24.dp),
                    )
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Glowing Speaker Crest Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(crestColor.copy(alpha = 0.28f))
                            .border(2.dp, crestColor, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = (activeCaption?.speakerName?.firstOrNull() ?: 'H').uppercase(),
                            style = HoloVoiceTokens.TitleSpatial,
                            color = HoloVoiceTokens.TextPrimary,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = activeCaption?.speakerName ?: "HoloVoice Narrator",
                            style = HoloVoiceTokens.TitleSpatial,
                            color = crestColor,
                            maxLines = 1,
                        )
                        val emotion = activeCaption?.emotion?.replaceFirstChar { it.uppercase() } ?: "Calm"
                        val stateTag = if (activeCaption?.isFinal == false) "Streaming…" else "Locked"
                        Text(
                            text = "$emotion · $stateTag · ${((activeCaption?.confidence ?: 0.95f) * 100).toInt()}%",
                            style = HoloVoiceTokens.MetadataLabel,
                            color = HoloVoiceTokens.TextMetadata,
                            maxLines = 1,
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    Text(
                        text = (activeCaption?.lang ?: "en").uppercase(),
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary,
                    )
                }

                // Theatrical streaming caption body (>= 19sp Medium+)
                Text(
                    text = if (activeCaption?.isFinal == false) "$displayedText ▌" else displayedText,
                    style = if (activeCaption?.isFinal == false) HoloVoiceTokens.CaptionPartial else HoloVoiceTokens.CaptionGalgame,
                    color = HoloVoiceTokens.TextPrimary,
                    maxLines = 4,
                )

                if (state.providerConfig.bilingualEnabled && !activeCaption?.translation.isNullOrBlank()) {
                    Text(
                        text = activeCaption?.translation.orEmpty(),
                        style = HoloVoiceTokens.TranslationBody,
                        color = crestColor.copy(alpha = 0.92f),
                        maxLines = 3,
                    )
                }
            }
        }
    }
}
