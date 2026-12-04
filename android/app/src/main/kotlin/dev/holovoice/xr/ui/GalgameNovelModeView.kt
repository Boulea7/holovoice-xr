package dev.holovoice.xr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.state.HoloVoiceUiState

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
    onToggleBookmark: (CaptionSegment) -> Unit,
) {
    val activeCaption = state.headlineCaption
    val activeSpeaker = state.speakers.firstOrNull { it.id == activeCaption?.speakerId }
    // T11: color-blind-safe preset remaps interlocutor colors at render time.
    val crestHex = when {
        activeSpeaker != null -> speakerDisplayHex(
            state, activeSpeaker.id, activeSpeaker.colorHex, state.appearance,
        )
        activeCaption?.isSelf == true -> "#38BDF8"
        else -> "#A78BFA"
    }
    val rawCrestColor = HoloVoiceTokens.parseSpeakerColor(crestHex)
    val crestColor by animateColorAsState(
        targetValue = rawCrestColor,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "galgameCrest",
    )

    // T16: bookmarks live in controller state (persisted by BookmarkStore, exported with the
    // transcript). A rolling partial is pinned through its locked final when one already exists.
    val bookmarkTarget = activeCaption?.let { partial ->
        state.segments.lastOrNull { it.utteranceId == partial.utteranceId && it.isFinal } ?: partial
    }
    val isBookmarked = bookmarkTarget != null && state.bookmarkedSegmentIds.contains(bookmarkTarget.id)
    var metadataOpen by remember { mutableStateOf(false) }

    // T01: one shared deterministic typewriter drives BOTH streaming char-by-char reveal and
    // the finalized-line typewriter (the reveal cursor chases growing partial text).
    // T11: reduce-motion preference reveals the whole line immediately.
    val fullText = activeCaption?.text.orEmpty()
    val reveal = rememberCaptionReveal(activeCaption, reduceMotion = state.appearance.reduceMotion)
    val displayedText = if (fullText.isEmpty()) {
        stringResource(R.string.galgame_waiting)
    } else {
        reveal.displayedText().ifEmpty { fullText.first().toString() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                    val spColor = HoloVoiceTokens.parseSpeakerColor(
                        speakerDisplayHex(state, spk.id, spk.colorHex, state.appearance),
                    )
                    val isActive = spk.id == activeSpeaker?.id
                    Row(
                        modifier = Modifier
                            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner),
                                if (isActive) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurfaceSubtle)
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

            if (bookmarkTarget != null) {
                Button(
                    onClick = { onToggleBookmark(bookmarkTarget) },
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isBookmarked) crestColor.copy(alpha = 0.28f) else HoloVoiceTokens.SlateGlassChip,
                        contentColor = if (isBookmarked) crestColor else HoloVoiceTokens.ChipTextLight,
                    ),
                ) {
                    Text(
                        text = "${stringResource(if (isBookmarked) R.string.galgame_quoted else R.string.galgame_pin_quote)} (${state.bookmarks.size})",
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
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner), HoloVoiceTokens.GlassSurfaceElevated)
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
                        val spColor = HoloVoiceTokens.parseSpeakerColor(
                            speakerDisplayHex(
                                state, seg.speakerId, sp?.colorHex ?: "#A78BFA", state.appearance,
                            ),
                        )
                        val quoted = state.bookmarkedSegmentIds.contains(seg.id)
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
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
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
                            CaptionIconButton(
                                label = R.string.galgame_bookmark_toggle,
                                glyph = R.drawable.ic_hv_pin,
                                active = quoted,
                                onClick = { onToggleBookmark(seg) },
                            )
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
                .spatialGlass(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 24.dp, bottomEnd = 24.dp),
                    state.appearance.surfaceColor(HoloVoiceTokens.GlassSurfaceElevated), 3.dp)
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
                        .background(crestColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = (activeCaption?.speakerName?.firstOrNull() ?: 'H').uppercase(),
                        style = HoloVoiceTokens.TitleSpatial,
                        color = HoloVoiceTokens.TextPrimary,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeCaption?.speakerName ?: stringResource(R.string.app_name),
                        style = HoloVoiceTokens.TitleSpatial,
                        color = crestColor,
                        maxLines = 1,
                    )
                }

                // T16: operational telemetry (tier/state/confidence/language pair/azimuth) is
                // no longer painted on the performance frame; it lives behind this metadata panel.
                CaptionIconButton(
                    label = R.string.galgame_metadata,
                    glyph = R.drawable.ic_hv_info,
                    active = metadataOpen,
                    onClick = { metadataOpen = true },
                )
            }

            // Streaming / locked original text (T11: user font scale + line spacing + contrast)
            Text(
                text = if (activeCaption?.isFinal == false) "$displayedText ▌" else displayedText,
                style = if (activeCaption?.isFinal == false) {
                    HoloVoiceTokens.CaptionPartial.copy(
                        fontSize = state.appearance.captionFontSizeSp(18f).sp,
                        lineHeight = state.appearance.captionLineHeightSp(26f).sp,
                    )
                } else {
                    HoloVoiceTokens.CaptionGalgame.copy(
                        fontSize = state.appearance.captionFontSizeSp(21f).sp,
                        lineHeight = state.appearance.captionLineHeightSp(30f).sp,
                    )
                },
                color = state.appearance.primaryTextColor(HoloVoiceTokens.TextPrimary),
                maxLines = 4,
            )

            // Simultaneous real-time translation line
            if (state.providerConfig.bilingualEnabled && !activeCaption?.translation.isNullOrBlank()) {
                Text(
                    text = activeCaption?.translation.orEmpty(),
                    style = HoloVoiceTokens.TranslationBody.copy(
                        fontSize = state.appearance.captionFontSizeSp(17f).sp,
                        lineHeight = state.appearance.captionLineHeightSp(24f).sp,
                    ),
                    color = crestColor.copy(alpha = 0.94f),
                    maxLines = 3,
                )
            }

            // T17 emotion + laughter/applause/music event tags (localized chips).
            CaptionEventChips(
                events = activeCaption?.events ?: emptyList(),
                emotion = activeCaption?.emotion,
            )
        }
    }

    // T16 telemetry drawer (tier/state/confidence/language pair/azimuth/emotion).
    if (metadataOpen) {
        CaptionMetadataOverlay(
            segment = bookmarkTarget,
            speaker = activeSpeaker,
            tier = state.activeComputeTier,
            onClose = { metadataOpen = false },
        )
    }
    }
}
