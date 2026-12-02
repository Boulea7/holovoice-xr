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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import dev.holovoice.xr.state.HoloVoiceUiState
import java.util.Locale
import kotlin.math.abs

/**
 * Mode 1 — Spatial Per-Speaker MR Mode:
 * - Cloud Crystal glass caption pills positioned beneath each active speaker (y - 0.35m billboard follow)
 * - 1-pinch Gaze-Pin (`WorldAnchor`) + optional Camera2 Face-Box anchor toggle
 * - Subtle peripheral edge chevrons when an interlocutor speaks outside +-32 deg FOV
 * - Distinct Self docked compact pill along lower center so self-speech stays unobtrusive
 */
@Composable
fun SpatialMrCaptionsView(
    state: HoloVoiceUiState,
    onTogglePin: (String) -> Unit,
    onFocusSpeaker: (String) -> Unit,
    onPanYaw: (Float) -> Unit,
    onResetYaw: () -> Unit,
    onToggleFaceAssist: () -> Unit,
    isFullStage: Boolean = false,
) {
    val interlocutors = state.activeInterlocutors
    val inFovSpeakers = interlocutors.filter { sp ->
        (state.projections[sp.id]?.visibility ?: FovVisibility.IN_FOV) == FovVisibility.IN_FOV
    }
    val offLeftSpeakers = interlocutors.filter { sp ->
        state.projections[sp.id]?.visibility == FovVisibility.OFF_FOV_LEFT
    }
    val offRightSpeakers = interlocutors.filter { sp ->
        state.projections[sp.id]?.visibility == FovVisibility.OFF_FOV_RIGHT
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        // Ergonomic gaze / camera-assist control strip (helpful in PICO Emulator & controller fallback)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Button(
                onClick = { onPanYaw(-24f) },
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                leadingIcon = {
                    SpatialGlyph(iconRes = R.drawable.ic_hv_chevron_left)
                },
            ) {
                Text(
                    text = stringResource(R.string.spatial_pan_left),
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }

            Button(
                onClick = onResetYaw,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
            ) {
                Text(
                    text = "${stringResource(R.string.spatial_pan_center)} (${state.viewerYawDeg.toInt()}°)",
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }

            Button(
                onClick = { onPanYaw(24f) },
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                trailingIcon = {
                    SpatialGlyph(iconRes = R.drawable.ic_hv_chevron_right)
                },
            ) {
                Text(
                    text = stringResource(R.string.spatial_pan_right),
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = onToggleFaceAssist,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.faceBoxAssistEnabled) HoloVoiceTokens.LiveEmeraldContainer else HoloVoiceTokens.GlassSurfaceSubtle,
                    contentColor = if (state.faceBoxAssistEnabled) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.TextSecondary,
                ),
                leadingIcon = {
                    SpatialGlyph(iconRes = R.drawable.ic_hv_camera)
                },
            ) {
                Text(
                    text = stringResource(
                        if (state.faceBoxAssistEnabled) R.string.spatial_face_assist_on
                        else R.string.spatial_face_assist_off,
                    ),
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }
        }

        // Spatial Field Stage: Interlocutor Anchored Glass Pills + Peripheral Off-FOV Chevrons
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(if (isFullStage) HoloVoiceTokens.GlassSurfaceSubtle else HoloVoiceTokens.GlassSurface)
                .border(1.dp, HoloVoiceTokens.GlassBorder, RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .padding(20.dp),
        ) {
            // Anchored In-FOV speaker caption cards arranged spatially left-to-right by relative azimuth
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sortedVisible = inFovSpeakers.sortedBy { state.projections[it.id]?.relativeAzimuthDeg ?: 0f }
                if (sortedVisible.isEmpty()) {
                    Text(
                        text = "All active speakers are outside your current ±32° view — tap an edge chevron to turn.",
                        style = HoloVoiceTokens.TranslationBody,
                        color = HoloVoiceTokens.TextSecondary,
                    )
                } else {
                    sortedVisible.forEach { speaker ->
                        SpeakerAnchorCaptionCard(
                            speaker = speaker,
                            projection = state.projections[speaker.id],
                            caption = state.latestCaptionForSpeaker(speaker.id),
                            bilingualEnabled = state.providerConfig.bilingualEnabled,
                            onTogglePin = { onTogglePin(speaker.id) },
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }

            // Subtle peripheral left off-FOV edge chevron pill
            if (offLeftSpeakers.isNotEmpty()) {
                val primary = offLeftSpeakers.maxByOrNull { it.lastSpokeMs } ?: offLeftSpeakers.first()
                PeripheralEdgeChevron(
                    speaker = primary,
                    projection = state.projections[primary.id],
                    isLeft = true,
                    onTurnToSpeaker = { onFocusSpeaker(primary.id) },
                    modifier = Modifier.align(Alignment.CenterStart),
                )
            }

            // Subtle peripheral right off-FOV edge chevron pill
            if (offRightSpeakers.isNotEmpty()) {
                val primary = offRightSpeakers.maxByOrNull { it.lastSpokeMs } ?: offRightSpeakers.first()
                PeripheralEdgeChevron(
                    speaker = primary,
                    projection = state.projections[primary.id],
                    isLeft = false,
                    onTurnToSpeaker = { onFocusSpeaker(primary.id) },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }

        // Distinct Self Docked Compact Pill along the lower-center edge
        SelfDockedCompactPill(
            selfSpeaker = state.selfSpeaker,
            caption = state.latestCaptionForSpeaker(state.selfSpeaker.id),
            bilingualEnabled = state.providerConfig.bilingualEnabled,
            micRms = state.micRmsLevel,
        )
    }
}

@Composable
private fun SpeakerAnchorCaptionCard(
    speaker: SpeakerProfile,
    projection: SpeakerProjection?,
    caption: CaptionSegment?,
    bilingualEnabled: Boolean,
    onTogglePin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = HoloVoiceTokens.parseSpeakerColor(speaker.colorHex)
    val isLive = speaker.active || (caption != null && !caption.isFinal)
    val borderColor = if (isLive) accent.copy(alpha = 0.85f) else HoloVoiceTokens.GlassBorder
    val azText = projection?.let { "${it.relativeAzimuthDeg.toInt()}°" } ?: "${speaker.anchor.azimuthDeg.toInt()}°"
    val distText = String.format(Locale.US, "%.1fm", speaker.anchor.distanceM)

    Column(
        modifier = modifier
            .widthIn(min = 280.dp, max = 440.dp)
            .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .background(if (isLive) HoloVoiceTokens.GlassSurfaceElevated else HoloVoiceTokens.GlassSurfaceSubtle)
            .border(width = if (isLive) 2.dp else 1.dp, color = borderColor, shape = RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Color-coded glass nameplate + spatial anchor coordinates + 1-pinch Gaze-Pin
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = speaker.name,
                    style = HoloVoiceTokens.NameplateLabel,
                    color = accent,
                    maxLines = 1,
                )
                Text(
                    text = "$azText · $distText · y-0.35m · ${(speaker.confidence * 100).toInt()}%",
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 1,
                )
            }

            Button(
                onClick = onTogglePin,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (speaker.anchor.pinned) accent.copy(alpha = 0.28f) else HoloVoiceTokens.GlassSurfaceSubtle,
                    contentColor = if (speaker.anchor.pinned) accent else HoloVoiceTokens.TextSecondary,
                ),
                leadingIcon = {
                    SpatialGlyph(iconRes = R.drawable.ic_hv_pin, glyphSize = HoloVoiceTokens.GlyphSmall)
                },
            ) {
                Text(
                    text = stringResource(if (speaker.anchor.pinned) R.string.spatial_pinned else R.string.spatial_pin_gaze),
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }
        }

        // Rolling italic hypothesis vs crisp locked final text
        if (caption == null) {
            Text(
                text = "Anchored under ${speaker.name} — awaiting speech…",
                style = HoloVoiceTokens.CaptionPartial,
                color = HoloVoiceTokens.TextMetadata,
                maxLines = 3,
            )
        } else {
            Text(
                text = if (caption.isFinal) caption.text else "${caption.text} …",
                style = if (caption.isFinal) HoloVoiceTokens.CaptionFinal else HoloVoiceTokens.CaptionPartial,
                color = if (caption.isFinal) HoloVoiceTokens.TextPrimary else HoloVoiceTokens.TextSecondary,
                maxLines = 4,
            )
            if (bilingualEnabled && !caption.translation.isNullOrBlank()) {
                Text(
                    text = caption.translation,
                    style = HoloVoiceTokens.TranslationBody,
                    color = accent.copy(alpha = 0.92f),
                    maxLines = 3,
                )
            }
        }
    }
}

@Composable
private fun PeripheralEdgeChevron(
    speaker: SpeakerProfile,
    projection: SpeakerProjection?,
    isLeft: Boolean,
    onTurnToSpeaker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = HoloVoiceTokens.parseSpeakerColor(speaker.colorHex)
    val deg = abs(projection?.relativeAzimuthDeg?.toInt() ?: 40)
    Button(
        onClick = onTurnToSpeaker,
        modifier = modifier.heightIn(min = HoloVoiceTokens.HitMin),
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = accent.copy(alpha = 0.28f),
            contentColor = HoloVoiceTokens.TextPrimary,
        ),
        leadingIcon = if (isLeft) {
            {
                SpatialGlyph(
                    iconRes = R.drawable.ic_hv_chevron_left,
                    contentDescription = stringResource(R.string.spatial_off_fov_left),
                    tint = accent,
                    glyphSize = HoloVoiceTokens.GlyphChevron,
                )
            }
        } else null,
        trailingIcon = if (!isLeft) {
            {
                SpatialGlyph(
                    iconRes = R.drawable.ic_hv_chevron_right,
                    contentDescription = stringResource(R.string.spatial_off_fov_right),
                    tint = accent,
                    glyphSize = HoloVoiceTokens.GlyphChevron,
                )
            }
        } else null,
    ) {
        Text(
            text = "${speaker.name} · ${deg}°",
            style = HoloVoiceTokens.NameplateLabel,
            maxLines = 1,
        )
    }
}

@Composable
private fun SelfDockedCompactPill(
    selfSpeaker: SpeakerProfile,
    caption: CaptionSegment?,
    bilingualEnabled: Boolean,
    micRms: Float,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .background(HoloVoiceTokens.SelfSkyContainer)
            .border(1.dp, HoloVoiceTokens.SelfSky.copy(alpha = 0.55f), RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(HoloVoiceTokens.SelfSky),
            )
            Text(
                text = "${selfSpeaker.name} · ${stringResource(R.string.spatial_self_dock_label)}",
                style = HoloVoiceTokens.NameplateLabel,
                color = HoloVoiceTokens.SelfSky,
                maxLines = 1,
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = caption?.text ?: "Your voice appears cleanly docked here without cluttering room anchors.",
                style = if (caption?.isFinal == false) HoloVoiceTokens.CaptionPartial else HoloVoiceTokens.TranslationBody,
                color = HoloVoiceTokens.TextPrimary,
                maxLines = 2,
            )
            if (bilingualEnabled && !caption?.translation.isNullOrBlank()) {
                Text(
                    text = caption?.translation.orEmpty(),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextSecondary,
                    maxLines = 1,
                )
            }
        }

        Text(
            text = "Mic ${(micRms * 100).toInt()}%",
            style = HoloVoiceTokens.MetadataLabel,
            color = HoloVoiceTokens.TextMetadata,
            maxLines = 1,
        )
    }
}
