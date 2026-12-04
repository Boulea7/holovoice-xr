package dev.holovoice.xr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * T15 — speaker management panel: rename, pick a color (with the color-blind-safe preset
 * remapping applied at render), and merge two tracks that the clustering separated for the same
 * person (manual unknown-speaker clustering). Merge uses a two-tap confirm to avoid accidental
 * attribution loss; the pure state transitions are tested in SpeakerManagementTest.
 */
@Composable
fun SpeakerManagementSheet(
    state: HoloVoiceUiState,
    onClose: () -> Unit,
    onRename: (speakerId: String, newName: String) -> Unit,
    onSetColor: (speakerId: String, colorHex: String) -> Unit,
    onMerge: (sourceId: String, targetId: String) -> Unit,
) {
    // Armed merge confirmation: sourceId -> targetId awaiting the second tap.
    var armedMerge by remember { mutableStateOf<Pair<String, String>?>(null) }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 620.dp, max = 880.dp)
                .spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.GlassModalSurface, 5.dp)
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.speaker_manage_title),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                CaptionButton(R.string.provider_cancel, onClose)
            }
            Text(
                text = stringResource(R.string.speaker_manage_hint),
                style = HoloVoiceTokens.MetadataLabel,
                color = HoloVoiceTokens.TextMetadata,
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.speakers, key = { it.id }) { speaker ->
                    SpeakerManageRow(
                        state = state,
                        speaker = speaker,
                        renaming = renamingId == speaker.id,
                        renameDraft = renameDraft,
                        armedTarget = armedMerge?.let { armed ->
                            if (armed.first == speaker.id) armed.second else null
                        },
                        otherSpeakers = state.speakers.filter { it.id != speaker.id },
                        onStartRename = {
                            renamingId = speaker.id
                            renameDraft = speaker.name
                        },
                        onRenameDraftChange = { renameDraft = it },
                        onCommitRename = {
                            if (renameDraft.trim().isNotEmpty()) onRename(speaker.id, renameDraft)
                            renamingId = null
                        },
                        onCancelRename = { renamingId = null },
                        onSetColor = { hex -> onSetColor(speaker.id, hex) },
                        onPickMergeTarget = { targetId ->
                            val armed = armedMerge
                            if (armed?.first == speaker.id && armed.second == targetId) {
                                onMerge(speaker.id, targetId)
                                armedMerge = null
                            } else {
                                armedMerge = speaker.id to targetId
                            }
                        },
                    )
                }
            }
            if (armedMerge != null) {
                Text(
                    text = stringResource(R.string.speaker_manage_merge_confirm),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.AttentionAmber,
                )
            }
        }
    }
}

@Composable
private fun SpeakerManageRow(
    state: HoloVoiceUiState,
    speaker: SpeakerProfile,
    renaming: Boolean,
    renameDraft: String,
    armedTarget: String?,
    otherSpeakers: List<SpeakerProfile>,
    onStartRename: () -> Unit,
    onRenameDraftChange: (String) -> Unit,
    onCommitRename: () -> Unit,
    onCancelRename: () -> Unit,
    onSetColor: (String) -> Unit,
    onPickMergeTarget: (String) -> Unit,
) {
    val displayHex = speakerDisplayHex(state, speaker.id, speaker.colorHex, state.appearance)
    val accent = HoloVoiceTokens.parseSpeakerColor(displayHex)
    val selfLabel = stringResource(R.string.speaker_manage_self)
    val enrolledLabel = stringResource(R.string.speaker_manage_enrolled)
    val subtitle = buildString {
        if (speaker.isSelf) append(selfLabel)
        if (speaker.enrolled || speaker.voiceprintVector.isNotEmpty()) {
            if (isNotEmpty()) append(" · ")
            append(enrolledLabel)
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth()
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.ChipCorner), HoloVoiceTokens.GlassSurface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = speaker.name.firstOrNull()?.uppercase() ?: "?",
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = speaker.name.ifBlank { speaker.id },
                    style = HoloVoiceTokens.NameplateLabel,
                    color = accent,
                    maxLines = 1,
                )
                Text(
                    text = subtitle,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 1,
                )
            }
            if (!renaming) {
                CaptionButton(R.string.speaker_manage_rename, onStartRename)
            }
        }

        if (renaming) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HoloVoiceTextField(
                    value = renameDraft,
                    onValueChange = onRenameDraftChange,
                    modifier = Modifier.weight(1f),
                    placeholderText = stringResource(R.string.spatial_rename_hint),
                    singleLine = true,
                )
                CaptionButton(R.string.spatial_save_name, onCommitRename, primary = true)
                CaptionButton(R.string.provider_cancel, onCancelRename)
            }
        }

        // Color swatches (canonical clustering palette; the color-blind preset remaps at render).
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.speaker_manage_color),
                style = HoloVoiceTokens.MetadataLabel,
                color = HoloVoiceTokens.TextMetadata,
            )
            SpeakerClusteringEngine.CANONICAL_PALETTE.forEach { hex ->
                ColorSwatch(
                    hex = hex,
                    isSelected = speaker.colorHex.equals(hex, ignoreCase = true),
                    onClick = { onSetColor(hex) },
                )
            }
        }

        // Merge targets: two-tap confirm handled by the parent's armed state.
        if (otherSpeakers.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.speaker_manage_merge_into),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                )
                otherSpeakers.take(5).forEach { target ->
                    val armed = armedTarget == target.id
                    MergeTargetChip(
                        label = target.name.ifBlank { target.id },
                        armed = armed,
                        onClick = { onPickMergeTarget(target.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ColorSwatch(hex: String, isSelected: Boolean, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val color = HoloVoiceTokens.parseSpeakerColor(hex)
    val shape = CircleShape
    Box(
        modifier = Modifier
            .size(HoloVoiceTokens.HitMin)
            .clip(shape)
            .clickable(interactionSource = interactions, indication = null, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(10.dp)
            .then(
                if (isSelected || focused) {
                    Modifier.border(2.dp, HoloVoiceTokens.SelfSky, shape)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(color),
        )
    }
}

@Composable
private fun MergeTargetChip(label: String, armed: Boolean, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(HoloVoiceTokens.PillCorner)
    Button(
        onClick = onClick,
        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin)
            .then(if (focused) Modifier.border(2.dp, HoloVoiceTokens.SelfSky, shape) else Modifier)
            .semantics { selected = armed },
        size = ButtonDefaults.Small,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (armed) HoloVoiceTokens.AttentionAmberContainer else HoloVoiceTokens.SlateGlassChip,
            contentColor = if (armed) HoloVoiceTokens.AttentionAmber else HoloVoiceTokens.ChipTextLight,
        ),
        interactionSource = interactions,
    ) {
        Text(label, style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
    }
}
