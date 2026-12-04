package dev.holovoice.xr.ui

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.export.ExportSaveState
import dev.holovoice.xr.model.ExportFormat
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * Mode 3 — Feishu Calm Live-Captions & Transcript Drawer Mode:
 * - Ultra-clean minimal live-caption bar (single calm line + speaker color dot + real-time bilingual line)
 * - Collapsible searchable speaker-grouped meeting transcript drawer (ZERO autoFocus!)
 * - 1-tap speaker filtering, Self-only filter, 1-pinch "Remember Voice" rename, and SRT/WebVTT/Markdown export
 * - Also powers the detached multi-window `HoloVoiceTranscriptWindow` with active voiceprint roster
 */
@Composable
fun FeishuCalmTranscriptView(
    state: HoloVoiceUiState,
    onToggleDrawer: () -> Unit,
    onUpdateSearch: (String) -> Unit,
    onSelectSpeakerFilter: (String?) -> Unit,
    onToggleSelfOnly: () -> Unit,
    onOpenRename: (String) -> Unit,
    onUpdateRenameDraft: (String) -> Unit,
    onCommitRename: () -> Unit,
    onCancelRename: () -> Unit,
    onExport: (ExportFormat) -> Unit,
    onSaveExport: () -> Unit,
    onCloseExportPreview: () -> Unit,
    onEditCaption: (segmentId: String, newText: String) -> Unit = { _, _ -> },
    onOpenSpeakerManagement: () -> Unit = {},
    isDetachedWindow: Boolean = false,
) {
    val liveCaption = state.headlineCaption
    val liveSpeaker = state.speakers.firstOrNull { it.id == liveCaption?.speakerId }
    val liveColor = HoloVoiceTokens.parseSpeakerColor(liveSpeaker?.colorHex ?: "#38BDF8")
    val context = LocalContext.current
    val shareChooserTitle = stringResource(R.string.export_share)
    // T15 inline caption correction editor.
    var editingSegmentId by remember { mutableStateOf<String?>(null) }
    var editDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        if (!isDetachedWindow) {
            // Ultra-clean minimal live-caption bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner), HoloVoiceTokens.GlassSurfaceElevated)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(liveColor),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = liveCaption?.let { "${it.speakerName}: ${it.text}" }
                            ?: stringResource(R.string.feishu_waiting),
                        style = if (liveCaption?.isFinal == false) HoloVoiceTokens.CaptionPartial else HoloVoiceTokens.CaptionFinal,
                        color = HoloVoiceTokens.TextPrimary,
                        maxLines = 2,
                    )
                    if (state.providerConfig.bilingualEnabled && !liveCaption?.translation.isNullOrBlank()) {
                        Text(
                            text = liveCaption?.translation.orEmpty(),
                            style = HoloVoiceTokens.TranslationBody,
                            color = HoloVoiceTokens.TextSecondary,
                            maxLines = 1,
                        )
                    }
                }

                Button(
                    onClick = onToggleDrawer,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.SlateGlassChip,
                        contentColor = HoloVoiceTokens.ChipTextLight,
                    ),
                ) {
                    Text(
                        text = stringResource(
                            if (state.transcriptDrawerOpen) R.string.feishu_drawer_close
                            else R.string.feishu_drawer_open,
                        ),
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }
        } else {
            // Voiceprint Roster Strip inside detached multi-window `HoloVoiceTranscriptWindow`
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner), HoloVoiceTokens.GlassSurfaceElevated)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.feishu_roster_title),
                    style = HoloVoiceTokens.NameplateLabel,
                    color = HoloVoiceTokens.SelfSky,
                )
                state.speakers.take(5).forEach { sp ->
                    val spColor = HoloVoiceTokens.parseSpeakerColor(sp.colorHex)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                            .background(HoloVoiceTokens.GlassSurfaceSubtle)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(spColor),
                        )
                        Text(
                            text = if (sp.enrolled) "${sp.name} ✓" else sp.name,
                            style = HoloVoiceTokens.MetadataLabel,
                            color = HoloVoiceTokens.TextPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        val drawerVisible = state.transcriptDrawerOpen || isDetachedWindow
        AnimatedVisibility(
            visible = drawerVisible,
            modifier = if (drawerVisible) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth(),
            enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                expandVertically(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)) + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.GlassSurface)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                // Search (explicit-tap only, ZERO autoFocus) + Live SRT / VTT / Markdown Export
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                ) {
                    HoloVoiceTextField(
                        value = state.searchQuery,
                        onValueChange = onUpdateSearch,
                        modifier = Modifier.weight(1f),
                        placeholderText = stringResource(R.string.feishu_search_placeholder),
                        singleLine = true,
                    )

                    Button(
                        onClick = { onExport(ExportFormat.SRT) },
                        enabled = !state.exportSaveState.busy,
                        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HoloVoiceTokens.SlateGlassChip,
                            contentColor = HoloVoiceTokens.ChipTextLight,
                        ),
                        leadingIcon = {
                            SpatialGlyph(iconRes = R.drawable.ic_hv_export, glyphSize = HoloVoiceTokens.GlyphSmall)
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.feishu_export_srt),
                            style = HoloVoiceTokens.MetadataLabel,
                            maxLines = 1,
                        )
                    }

                    Button(
                        onClick = { onExport(ExportFormat.VTT) },
                        enabled = !state.exportSaveState.busy,
                        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HoloVoiceTokens.SlateGlassChip,
                            contentColor = HoloVoiceTokens.ChipTextLight,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.feishu_export_vtt),
                            style = HoloVoiceTokens.MetadataLabel,
                            maxLines = 1,
                        )
                    }

                    Button(
                        onClick = { onExport(ExportFormat.MARKDOWN) },
                        enabled = !state.exportSaveState.busy,
                        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HoloVoiceTokens.SlateGlassChip,
                            contentColor = HoloVoiceTokens.ChipTextLight,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.feishu_export_md),
                            style = HoloVoiceTokens.MetadataLabel,
                            maxLines = 1,
                        )
                    }

                    // T17 screenplay / 台词本 plain-text script export.
                    Button(
                        onClick = { onExport(ExportFormat.SCREENPLAY) },
                        enabled = !state.exportSaveState.busy,
                        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HoloVoiceTokens.SlateGlassChip,
                            contentColor = HoloVoiceTokens.ChipTextLight,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.feishu_export_script),
                            style = HoloVoiceTokens.MetadataLabel,
                            maxLines = 1,
                        )
                    }
                }

                // Speaker filter strip (>= 60dp targets, >= 16dp gaps)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChipButton(
                        label = stringResource(R.string.feishu_filter_all),
                        selected = state.selectedSpeakerFilterId == null && !state.selfOnlyFilter,
                        onClick = { onSelectSpeakerFilter(null) },
                    )
                    FilterChipButton(
                        label = stringResource(R.string.feishu_filter_self),
                        selected = state.selfOnlyFilter,
                        onClick = onToggleSelfOnly,
                    )
                    state.speakers.filter { !it.isSelf }.take(4).forEach { sp ->
                        FilterChipButton(
                            label = sp.name,
                            selected = state.selectedSpeakerFilterId == sp.id,
                            onClick = { onSelectSpeakerFilter(sp.id) },
                        )
                    }
                    // T15 speaker management (rename / color / merge).
                    FilterChipButton(
                        label = stringResource(R.string.feishu_speakers),
                        selected = false,
                        onClick = onOpenSpeakerManagement,
                    )
                }

                // Inline Speaker Rename bar ("记住声音")
                AnimatedVisibility(visible = state.renameSpeakerId != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                            .background(HoloVoiceTokens.GlassSurfaceElevated)
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        HoloVoiceTextField(
                            value = state.renameDraft,
                            onValueChange = onUpdateRenameDraft,
                            modifier = Modifier.weight(1f),
                            placeholderText = stringResource(R.string.spatial_rename_hint),
                            singleLine = true,
                        )
                        Button(
                            onClick = onCommitRename,
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Regular,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                                contentColor = HoloVoiceTokens.PrimaryCtaContent,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.spatial_save_name),
                                style = HoloVoiceTokens.NameplateLabel,
                                maxLines = 1,
                            )
                        }
                        Button(
                            onClick = onCancelRename,
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Regular,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HoloVoiceTokens.SlateGlassChip,
                                contentColor = HoloVoiceTokens.ChipTextLight,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.provider_cancel),
                                style = HoloVoiceTokens.MetadataLabel,
                                maxLines = 1,
                            )
                        }
                    }
                }

                // T15 inline caption text correction editor.
                AnimatedVisibility(visible = editingSegmentId != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                            .background(HoloVoiceTokens.GlassSurfaceElevated)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        Text(
                            text = stringResource(R.string.caption_edit_title),
                            style = HoloVoiceTokens.NameplateLabel,
                            color = HoloVoiceTokens.SelfSky,
                        )
                        HoloVoiceTextField(
                            value = editDraft,
                            onValueChange = { editDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholderText = stringResource(R.string.caption_edit_title),
                            singleLine = false,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    val id = editingSegmentId
                                    if (id != null && editDraft.trim().isNotEmpty()) onEditCaption(id, editDraft)
                                    editingSegmentId = null
                                },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                                    contentColor = HoloVoiceTokens.PrimaryCtaContent,
                                ),
                            ) {
                                Text(
                                    text = stringResource(R.string.caption_edit_save),
                                    style = HoloVoiceTokens.NameplateLabel,
                                    maxLines = 1,
                                )
                            }
                            Button(
                                onClick = { editingSegmentId = null },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = HoloVoiceTokens.SlateGlassChip,
                                    contentColor = HoloVoiceTokens.ChipTextLight,
                                ),
                            ) {
                                Text(
                                    text = stringResource(R.string.provider_cancel),
                                    style = HoloVoiceTokens.NameplateLabel,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Export Preview Sheet OR Speaker-Grouped Transcript Feed
                if (state.exportPreviewFormat != null && state.exportPreviewContent != null) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                            .background(HoloVoiceTokens.GlassSurfaceElevated)
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.feishu_export_preview, state.exportPreviewFormat.label),
                                style = HoloVoiceTokens.NameplateLabel,
                                color = HoloVoiceTokens.SelfSky,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Button(
                                onClick = onCloseExportPreview,
                                enabled = !state.exportSaveState.busy,
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Regular,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = HoloVoiceTokens.SlateGlassChip,
                                    contentColor = HoloVoiceTokens.ChipTextLight,
                                ),
                            ) {
                                Text(text = stringResource(R.string.provider_cancel), style = HoloVoiceTokens.MetadataLabel)
                            }
                        }
                        val message = when (state.exportSaveState) {
                            ExportSaveState.PREPARING -> R.string.export_finishing_caption
                            ExportSaveState.CHOOSING -> R.string.export_choosing
                            ExportSaveState.WRITING -> R.string.export_writing
                            ExportSaveState.CANCELLED -> R.string.export_cancelled
                            ExportSaveState.FAILED -> R.string.export_failed
                            ExportSaveState.SAVED -> R.string.export_saved
                            ExportSaveState.READY -> null
                        }
                        if (message != null) Text(stringResource(message), style = HoloVoiceTokens.MetadataLabel)
                        if (!state.exportSaveState.busy) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = onSaveExport, modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin)) {
                                    Text(stringResource(if (state.exportSaveState == ExportSaveState.SAVED) R.string.export_another else R.string.export_choose_file))
                                }
                                // T17 system share entry: share the rendered transcript/script text
                                // through the Android share sheet (no FileProvider or new permission).
                                Button(
                                    onClick = {
                                        val text = state.exportPreviewContent.orEmpty()
                                        if (text.isNotBlank()) {
                                            runCatching {
                                                val send = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_TEXT, text)
                                                }
                                                context.startActivity(Intent.createChooser(send, shareChooserTitle))
                                            }
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HoloVoiceTokens.SlateGlassChip,
                                        contentColor = HoloVoiceTokens.ChipTextLight,
                                    ),
                                ) {
                                    Text(stringResource(R.string.export_share), style = HoloVoiceTokens.NameplateLabel, maxLines = 1)
                                }
                            }
                        }
                        LazyColumn(modifier = Modifier.weight(1f)) {
                            item {
                                Text(
                                    text = state.exportPreviewContent,
                                    style = HoloVoiceTokens.MetadataLabel,
                                    color = HoloVoiceTokens.TextSecondary,
                                )
                            }
                        }
                    }
                } else {
                    val itemsToShow = state.filteredTranscript
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        if (itemsToShow.isEmpty()) {
                            item {
                                Text(
                                    text = stringResource(R.string.feishu_empty_transcript),
                                    style = HoloVoiceTokens.TranslationBody,
                                    color = HoloVoiceTokens.TextMetadata,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        } else {
                            items(itemsToShow.asReversed(), key = { it.id }) { seg ->
                                val sp = state.speakers.firstOrNull { it.id == seg.speakerId }
                                val spColor = HoloVoiceTokens.parseSpeakerColor(sp?.colorHex ?: "#A78BFA")
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                                        .background(HoloVoiceTokens.GlassSurfaceSubtle)
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(spColor),
                                        )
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
                                        Spacer(modifier = Modifier.weight(1f))
                                        Button(
                                            onClick = {
                                                editingSegmentId = seg.id
                                                editDraft = seg.text
                                            },
                                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                            size = ButtonDefaults.Small,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = HoloVoiceTokens.SlateGlassChip,
                                                contentColor = HoloVoiceTokens.ChipTextLight,
                                            ),
                                            leadingIcon = { SpatialGlyph(iconRes = R.drawable.ic_hv_edit) },
                                        ) {
                                            Text(
                                                text = stringResource(R.string.feishu_edit),
                                                style = HoloVoiceTokens.MetadataLabel,
                                                maxLines = 1,
                                            )
                                        }
                                        Button(
                                            onClick = { onOpenRename(seg.speakerId) },
                                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                            size = ButtonDefaults.Small,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = HoloVoiceTokens.SlateGlassChip,
                                                contentColor = HoloVoiceTokens.ChipTextLight,
                                            ),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.feishu_rename),
                                                style = HoloVoiceTokens.MetadataLabel,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Text(
                                        text = seg.text,
                                        style = HoloVoiceTokens.CaptionFinal,
                                        color = HoloVoiceTokens.TextPrimary,
                                    )
                                    if (state.providerConfig.bilingualEnabled && !seg.translation.isNullOrBlank()) {
                                        Text(
                                            text = seg.translation,
                                            style = HoloVoiceTokens.TranslationBody,
                                            color = HoloVoiceTokens.TextSecondary,
                                        )
                                    }
                                    // T17 emotion / laughter / applause / music event tags.
                                    CaptionEventChips(events = seg.events, emotion = seg.emotion)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChipButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.SlateGlassChip,
            contentColor = if (selected) HoloVoiceTokens.SelfSky else HoloVoiceTokens.ChipTextLight,
        ),
    ) {
        Text(
            text = label,
            style = HoloVoiceTokens.MetadataLabel,
            maxLines = 1,
        )
    }
}
