package dev.holovoice.xr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.state.HoloVoiceUiState
import kotlinx.coroutines.delay

/**
 * Mode 2 — Immersive Bilingual Dialogue HUD (Galgame / MR translucent frame):
 * - Zero hardcoded quick-reply scripts! Displays ONLY real live speech and translations.
 * - Glowing speaker crest transitioning smoothly via Compose spring color animation
 * - Simultaneous Original Text + Real-Time Translated Text + live Quote Bookmark + Backlog drawer
 */
@Composable
fun GalgameNovelModeView(
    state: HoloVoiceUiState,
    onToggleBacklog: () -> Unit,
) {
    val activeCaption = state.headlineCaption
    val activeSpeaker = state.speakers.firstOrNull { it.id == activeCaption?.speakerId }
    val rawCrestColor = HoloVoiceTokens.parseSpeakerColor(
        activeSpeaker?.colorHex ?: if (activeCaption?.isSelf == true) "#38BDF8" else "#A78BFA",
    )
    val crestColor by animateColorAsState(
        targetValue = rawCrestColor,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "galgameCrest",
    )

    var bookmarkedIds by remember { mutableStateOf(setOf<String>()) }
    val isBookmarked = activeCaption != null && bookmarkedIds.contains(activeCaption.id)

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
            delay(16L)
        }
    }
    val displayedText = if (fullText.isEmpty()) {
        stringResource(R.string.galgame_waiting)
    } else {
        fullText.take(revealedChars.coerceAtLeast(1))
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Top live speaker cast presence + quote pin + Scene Backlog toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.speakers.take(5).forEach { spk ->
                    val spColor = HoloVoiceTokens.parseSpeakerColor(spk.colorHex)
                    val isActive = spk.id == activeSpeaker?.id
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                            .background(if (isActive) spColor.copy(alpha = 0.24f) else HoloVoiceTokens.GlassSurfaceSubtle)
                            .border(
                                width = if (isActive) 1.5.dp else 1.dp,
                                color = if (isActive) spColor else HoloVoiceTokens.GlassBorder,
                                shape = RoundedCornerShape(HoloVoiceTokens.PillCorner),
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(spColor),
                        )
                        Text(
                            text = spk.name,
                            style = HoloVoiceTokens.MetadataLabel,
                            color = if (isActive) HoloVoiceTokens.TextPrimary else HoloVoiceTokens.TextSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (activeCaption != null) {
                Button(
                    onClick = {
                        bookmarkedIds = if (isBookmarked) {
                            bookmarkedIds - activeCaption.id
                        } else {
                            bookmarkedIds + activeCaption.id
                        }
                    },
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isBookmarked) crestColor.copy(alpha = 0.28f) else HoloVoiceTokens.SlateGlassChip,
                        contentColor = if (isBookmarked) crestColor else HoloVoiceTokens.ChipTextLight,
                    ),
                ) {
                    Text(
                        text = "${stringResource(if (isBookmarked) R.string.galgame_quoted else R.string.galgame_pin_quote)} (${bookmarkedIds.size})",
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }

            Button(
                onClick = onToggleBacklog,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = HoloVoiceTokens.SlateGlassChip,
                    contentColor = HoloVoiceTokens.ChipTextLight,
                ),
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

        // Collapsible Live Scene History Backlog
        AnimatedVisibility(
            visible = state.galgameBacklogOpen,
            enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = HoloVoiceTokens.GapMin),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                    .background(HoloVoiceTokens.GlassSurfaceElevated)
                    .border(1.dp, HoloVoiceTokens.GlassBorder, RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                if (state.segments.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.galgame_empty_backlog),
                            style = HoloVoiceTokens.TranslationBody,
                            color = HoloVoiceTokens.TextMetadata,
                        )
                    }
                } else {
                    items(state.segments.asReversed(), key = { it.id }) { seg ->
                        val sp = state.speakers.firstOrNull { it.id == seg.speakerId }
                        val spColor = HoloVoiceTokens.parseSpeakerColor(sp?.colorHex ?: "#A78BFA")
                        val quoted = bookmarkedIds.contains(seg.id)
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
                                    if (quoted) {
                                        Text(
                                            text = "★ ${stringResource(R.string.galgame_quoted)}",
                                            style = HoloVoiceTokens.MetadataLabel,
                                            color = HoloVoiceTokens.AttentionAmber,
                                        )
                                    }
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
            }
        }

        if (!state.galgameBacklogOpen) {
            Spacer(modifier = Modifier.weight(1f))
        }

        // Bottom-arc Translucent Cloud Crystal Bilingual Dialogue Frame
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 24.dp, bottomEnd = 24.dp))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            crestColor.copy(alpha = 0.24f),
                            HoloVoiceTokens.GlassGalgameArc,
                        ),
                    ),
                )
                .border(
                    width = 1.5.dp,
                    color = crestColor.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 24.dp, bottomEnd = 24.dp),
                )
                .padding(horizontal = 28.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
                        text = activeCaption?.speakerName ?: stringResource(R.string.app_name),
                        style = HoloVoiceTokens.TitleSpatial,
                        color = crestColor,
                        maxLines = 1,
                    )
                    val stateTag = stringResource(
                        if (activeCaption?.isFinal == false) R.string.galgame_streaming
                        else R.string.galgame_locked,
                    )
                    val tierTag = stringResource(HoloVoiceTokens.tierLabelRes(state.activeComputeTier))
                    Text(
                        text = "$tierTag · $stateTag" + (activeCaption?.let { " · ${(it.confidence * 100).toInt()}%" } ?: ""),
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextMetadata,
                        maxLines = 1,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                if (activeCaption != null) {
                    Text(
                        text = buildString {
                            append(activeCaption.lang.uppercase())
                            if (state.providerConfig.bilingualEnabled && !activeCaption.targetLang.isNullOrBlank()) {
                                append(" → ")
                                append(activeCaption.targetLang.uppercase())
                            }
                        },
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary,
                    )
                }
            }

            // Streaming / locked original text
            Text(
                text = if (activeCaption?.isFinal == false) "$displayedText ▌" else displayedText,
                style = if (activeCaption?.isFinal == false) HoloVoiceTokens.CaptionPartial else HoloVoiceTokens.CaptionGalgame,
                color = HoloVoiceTokens.TextPrimary,
                maxLines = 4,
            )

            // Simultaneous real-time translation line
            if (state.providerConfig.bilingualEnabled && !activeCaption?.translation.isNullOrBlank()) {
                Text(
                    text = activeCaption?.translation.orEmpty(),
                    style = HoloVoiceTokens.TranslationBody,
                    color = crestColor.copy(alpha = 0.94f),
                    maxLines = 3,
                )
            }
        }
    }
}
