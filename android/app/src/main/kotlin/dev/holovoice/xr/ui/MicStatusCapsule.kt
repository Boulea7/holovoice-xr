package dev.holovoice.xr.ui

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.audio.MicCapsuleTone
import dev.holovoice.xr.audio.MicOccupancy
import dev.holovoice.xr.audio.micCapsuleTone
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.platform.LaunchActivity
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * T14 — persistent microphone status capsule in the main chrome: input source state, live RMS
 * level and occupancy/preemption. Tapping opens the coexistence details panel with the routing
 * entry (system sound settings) and the explicit no-self-monitor guarantee. The state machine
 * behind [HoloVoiceUiState.micStatus] is unit-tested in MicCoexistenceStateTest.
 */
@Composable
fun MicStatusCapsule(
    state: HoloVoiceUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val tone = micCapsuleTone(state.micStatus)
    val accent = micToneColor(tone)
    val label = stringResource(micStatusLabelRes(state))
    val level = when (state.micStatus.occupancy) {
        MicOccupancy.ENROLLMENT -> state.voiceprintModal.currentRms
        else -> state.micRmsLevel
    }
    val shape = RoundedCornerShape(HoloVoiceTokens.PillCorner)
    Row(
        modifier = modifier
            .heightIn(min = HoloVoiceTokens.HitMin)
            .clip(shape)
            .spatialGlass(shape, HoloVoiceTokens.SlateGlassChip, 2.dp)
            .then(if (focused || highContrastControls()) Modifier.border(2.dp, HoloVoiceTokens.SelfSky, shape) else Modifier)
            .clickable(interactionSource = interactions, indication = null, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SpatialGlyph(
            iconRes = if (tone == MicCapsuleTone.IDLE) R.drawable.ic_hv_mic_off else R.drawable.ic_hv_mic,
            tint = accent,
            glyphSize = 20.dp,
        )
        MicLevelBars(level = level, color = accent)
        Text(
            text = label,
            style = HoloVoiceTokens.MetadataLabel,
            color = if (tone == MicCapsuleTone.IDLE) HoloVoiceTokens.ChipTextLight else accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun MicLevelBars(level: Float, color: androidx.compose.ui.graphics.Color) {
    val clamped = level.coerceIn(0f, 1f)
    Row(
        modifier = Modifier.height(22.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val heights = listOf(6, 10, 14, 18, 22)
        heights.forEachIndexed { index, heightDp ->
            val active = clamped * 5f > index
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(heightDp.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (active) color else HoloVoiceTokens.GlassSurfaceSubtle),
            )
        }
    }
}

@Composable
fun MicStatusDetailsOverlay(
    state: HoloVoiceUiState,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val tone = micCapsuleTone(state.micStatus)
    val accent = micToneColor(tone)
    val level = when (state.micStatus.occupancy) {
        MicOccupancy.ENROLLMENT -> state.voiceprintModal.currentRms
        else -> state.micRmsLevel
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .spatialGlass(RoundedCornerShape(24.dp), HoloVoiceTokens.GlassModalSurface, 5.dp)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.mic_capsule_title),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                CaptionButton(R.string.provider_cancel, onClose)
            }

            DetailRow(
                label = stringResource(R.string.mic_capsule_status),
                value = stringResource(micStatusLabelRes(state)),
                valueColor = accent,
            )
            DetailRow(
                label = stringResource(R.string.mic_capsule_source),
                value = if (RuntimeStrings.isChinese()) state.audioSourceMode.labelZh else state.audioSourceMode.labelEn,
            )
            Column(
                modifier = Modifier.fillMaxWidth()
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.ChipCorner), HoloVoiceTokens.GlassSurface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.caption_input_level),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                )
                MicLevelBars(level = level, color = accent)
                Text(
                    text = "${(level.coerceIn(0f, 1f) * 100).toInt()}%",
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextSecondary,
                )
            }

            Text(
                text = stringResource(R.string.mic_capsule_no_monitor),
                style = HoloVoiceTokens.TranslationBody,
                color = HoloVoiceTokens.TextSecondary,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CaptionButton(
                    label = R.string.mic_capsule_sound_settings,
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_SOUND_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
                CaptionButton(
                    label = R.string.perm_system_settings,
                    onClick = { LaunchActivity.openAppSettings() },
                )
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = HoloVoiceTokens.TextPrimary) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.ChipCorner), HoloVoiceTokens.GlassSurface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = HoloVoiceTokens.MetadataLabel,
            color = HoloVoiceTokens.TextMetadata,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Text(
            text = value,
            style = HoloVoiceTokens.NameplateLabel,
            color = valueColor,
            maxLines = 2,
        )
    }
}

@Composable
private fun micToneColor(tone: MicCapsuleTone): androidx.compose.ui.graphics.Color = when (tone) {
    MicCapsuleTone.LIVE -> HoloVoiceTokens.LiveEmerald
    MicCapsuleTone.ENROLLING -> HoloVoiceTokens.SpeakerViolet
    MicCapsuleTone.WARNING -> HoloVoiceTokens.AttentionAmber
    MicCapsuleTone.IDLE -> HoloVoiceTokens.TextMetadata
}

private fun micStatusLabelRes(state: HoloVoiceUiState): Int = when (state.micStatus.occupancy) {
    MicOccupancy.CAPTIONS -> R.string.mic_capsule_live
    MicOccupancy.ENROLLMENT -> R.string.mic_capsule_enrolling
    MicOccupancy.PREEMPTED -> R.string.mic_capsule_preempted
    MicOccupancy.INACTIVE -> R.string.mic_capsule_idle
}
