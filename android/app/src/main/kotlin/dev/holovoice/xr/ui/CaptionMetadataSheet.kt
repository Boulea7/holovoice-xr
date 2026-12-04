package dev.holovoice.xr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.SpeakerProfile

/**
 * T16 — long-press/info metadata panel for the galgame performance frame. The stage frame itself
 * shows only speaker name + line + translation; all operational telemetry lives here.
 */
@Composable
fun CaptionMetadataOverlay(
    segment: CaptionSegment?,
    speaker: SpeakerProfile?,
    tier: ComputeTier,
    onClose: () -> Unit,
) {
    val lines = CaptionTelemetry.lines(
        segment = segment,
        speaker = speaker,
        tier = tier,
        streamingLabel = stringResource(R.string.galgame_streaming),
        lockedLabel = stringResource(R.string.galgame_locked),
    )
    Box(
        modifier = Modifier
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.galgame_metadata_title),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                CaptionButton(R.string.provider_cancel, onClose)
            }
            if (lines.isEmpty()) {
                Text(
                    text = stringResource(R.string.galgame_metadata_empty),
                    style = HoloVoiceTokens.TranslationBody,
                    color = HoloVoiceTokens.TextSecondary,
                )
            }
            lines.forEach { line ->
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .spatialGlass(RoundedCornerShape(HoloVoiceTokens.ChipCorner), HoloVoiceTokens.GlassSurface)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(metadataLabelRes(line.kind)),
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextMetadata,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    Text(
                        text = line.value,
                        style = HoloVoiceTokens.NameplateLabel,
                        color = HoloVoiceTokens.TextPrimary,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

private fun metadataLabelRes(kind: CaptionTelemetryKind): Int = when (kind) {
    CaptionTelemetryKind.TIER -> R.string.telemetry_tier
    CaptionTelemetryKind.STATE -> R.string.telemetry_state
    CaptionTelemetryKind.CONFIDENCE -> R.string.telemetry_confidence
    CaptionTelemetryKind.LANGUAGE_PAIR -> R.string.telemetry_language_pair
    CaptionTelemetryKind.AZIMUTH -> R.string.telemetry_azimuth
    CaptionTelemetryKind.ANCHOR_SOURCE -> R.string.telemetry_anchor_source
    CaptionTelemetryKind.EMOTION -> R.string.telemetry_emotion
    CaptionTelemetryKind.EVENTS -> R.string.telemetry_events
}
