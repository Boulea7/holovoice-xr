package dev.holovoice.xr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import dev.holovoice.xr.spatial.AnchoringMode
import dev.holovoice.xr.spatial.FaceTrackingSensorState
import dev.holovoice.xr.spatial.RadialSeatPreset
import dev.holovoice.xr.state.HoloVoiceUiState
import java.util.Locale
import kotlin.math.abs

/**
 * Mode 1 — Real Production Spatial Speaker-Anchored MR Mode:
 * - Multi-Mode 3D Speaker Anchoring:
 *   1. Full Space Face Track (SpatialML/Camera2 cranium upper-chest pose + StagePoseHistory + jawOpen/VAD lock + One-Euro + 2cm deadzone)
 *   2. Gaze-Pin `WorldAnchor` ("钉在此处 / Pin Here" using live Eye/Controller/HMD ray)
 *   3. Radial Seat Map (quick 9 / 10 / 12 / 2 / 3 o'clock meeting seat assignment)
 *   4. Lazy-Follow Lower-Peripheral HUD + Off-FoV Directional Chevrons
 * - Crisp Galgame/MR translucent cards showing Original Text + Real-Time Translation simultaneously,
 *   Speaker Color Badge, and 1-pinch inline Rename ("记住声音 = 张三")
 * - Subtle wearer ("ME") lower-peripheral dock with smooth damped RMS meter
 * - Honest runtime permission onboarding & offline model guide (ZERO manual yaw pan buttons, ZERO demo actors!)
 */
@Composable
fun SpatialMrCaptionsView(
    state: HoloVoiceUiState,
    anchoringMode: AnchoringMode,
    faceSensorState: FaceTrackingSensorState,
    detectedFaceCount: Int,
    onSelectAnchoringMode: (AnchoringMode) -> Unit,
    onPinSpeaker: (String) -> Unit,
    onUnpinSpeaker: (String) -> Unit,
    onAssignRadialSeat: (String, RadialSeatPreset) -> Unit,
    onRenameSpeakerQuick: (String, String) -> Unit,
    onFocusSpeaker: (String) -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onOpenProviders: () -> Unit,
    onRefreshModels: () -> Unit,
    isFullStage: Boolean = false,
) {
    val haptics = rememberHoloVoiceHaptics()
    val interlocutors = state.activeInterlocutors
    val inFovSpeakers = if (anchoringMode == AnchoringMode.PERIPHERAL_HUD) {
        interlocutors
    } else {
        interlocutors.filter { sp ->
            (state.projections[sp.id]?.visibility ?: FovVisibility.IN_FOV) == FovVisibility.IN_FOV
        }
    }
    val offLeftSpeakers = if (anchoringMode == AnchoringMode.PERIPHERAL_HUD) {
        emptyList()
    } else {
        interlocutors.filter { sp ->
            state.projections[sp.id]?.visibility == FovVisibility.OFF_FOV_LEFT
        }
    }
    val offRightSpeakers = if (anchoringMode == AnchoringMode.PERIPHERAL_HUD) {
        emptyList()
    } else {
        interlocutors.filter { sp ->
            state.projections[sp.id]?.visibility == FovVisibility.OFF_FOV_RIGHT
        }
    }

    var selectedSeatSpeakerId by remember { mutableStateOf<String?>(null) }
    val activeSeatSpeaker = interlocutors.firstOrNull { it.id == selectedSeatSpeakerId }
        ?: interlocutors.firstOrNull { it.active }
        ?: interlocutors.firstOrNull()

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        // Multi-Mode 3D Anchoring Selector Strip (zero manual -24°/+24° yaw simulation buttons!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            val modeTabs = listOf(
                AnchoringMode.AUTO_FACE_STAGE to R.string.anchor_mode_face,
                AnchoringMode.GAZE_PIN to R.string.anchor_mode_gaze,
                AnchoringMode.RADIAL_SEAT_MAP to R.string.anchor_mode_seat,
                AnchoringMode.PERIPHERAL_HUD to R.string.anchor_mode_hud,
            )
            modeTabs.forEach { (mode, labelRes) ->
                val selected = anchoringMode == mode
                val containerColor by animateColorAsState(
                    targetValue = if (selected) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.SlateGlassChip,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "anchorTabBg",
                )
                val contentColor by animateColorAsState(
                    targetValue = if (selected) HoloVoiceTokens.SelfSky else HoloVoiceTokens.ChipTextLight,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "anchorTabFg",
                )
                Button(
                    onClick = { onSelectAnchoringMode(mode) },
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = containerColor,
                        contentColor = contentColor,
                    ),
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // Truthful sensor status badge
            val faceStatusRes = when {
                !state.cameraPermissionGranted -> R.string.face_status_perm
                faceSensorState == FaceTrackingSensorState.ACTIVE_STAGE -> R.string.face_status_active
                else -> R.string.face_status_fallback
            }
            val faceBadgeText = if (faceSensorState == FaceTrackingSensorState.ACTIVE_STAGE && detectedFaceCount > 0) {
                "${stringResource(faceStatusRes)} ($detectedFaceCount)"
            } else {
                stringResource(faceStatusRes)
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                    .background(HoloVoiceTokens.SlateGlassChip)
                    .border(1.dp, HoloVoiceTokens.GlassBorder, RoundedCornerShape(HoloVoiceTokens.PillCorner))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (faceSensorState == FaceTrackingSensorState.ACTIVE_STAGE) HoloVoiceTokens.LiveEmerald
                            else HoloVoiceTokens.SelfSky,
                        ),
                )
                Text(
                    text = faceBadgeText,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.ChipTextLight,
                    maxLines = 1,
                )
            }
        }

        // Quick Radial Seat Map Panel (9 / 10 / 12 / 2 / 3 o'clock meeting assignment)
        AnimatedVisibility(
            visible = anchoringMode == AnchoringMode.RADIAL_SEAT_MAP && interlocutors.isNotEmpty(),
            enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                    .background(HoloVoiceTokens.GlassSurfaceElevated)
                    .border(1.dp, HoloVoiceTokens.GlassBorderActive, RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                ) {
                    Text(
                        text = stringResource(R.string.spatial_radial_title),
                        style = HoloVoiceTokens.NameplateLabel,
                        color = HoloVoiceTokens.SelfSky,
                    )
                    Text(
                        text = stringResource(R.string.spatial_radial_hint),
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextMetadata,
                        maxLines = 1,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                ) {
                    interlocutors.take(4).forEach { spk ->
                        val picked = activeSeatSpeaker?.id == spk.id
                        val accent = HoloVoiceTokens.parseSpeakerColor(spk.colorHex)
                        Button(
                            onClick = { selectedSeatSpeakerId = spk.id },
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (picked) accent.copy(alpha = 0.28f) else HoloVoiceTokens.SlateGlassChip,
                                contentColor = if (picked) HoloVoiceTokens.TextPrimary else HoloVoiceTokens.ChipTextLight,
                            ),
                        ) {
                            Text(text = spk.name, style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    if (activeSeatSpeaker != null) {
                        val seatResPairs = listOf(
                            RadialSeatPreset.NINE_OCLOCK to R.string.seat_9,
                            RadialSeatPreset.TEN_OCLOCK to R.string.seat_10,
                            RadialSeatPreset.TWELVE_OCLOCK to R.string.seat_12,
                            RadialSeatPreset.TWO_OCLOCK to R.string.seat_2,
                            RadialSeatPreset.THREE_OCLOCK to R.string.seat_3,
                        )
                        seatResPairs.forEach { (preset, labelRes) ->
                            val isCurrent = abs(activeSeatSpeaker.anchor.azimuthDeg - preset.azimuthDeg) <= 8f
                            Button(
                                onClick = {
                                    onAssignRadialSeat(activeSeatSpeaker.id, preset)
                                    haptics.confirmAction()
                                },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isCurrent) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.SlateGlassChip,
                                    contentColor = if (isCurrent) HoloVoiceTokens.SelfSky else HoloVoiceTokens.ChipTextLight,
                                ),
                            ) {
                                Text(text = stringResource(labelRes), style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // Spatial Field Stage: Permission Gate / Offline Model Guide / Anchored Speaker Bilingual Cards
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(if (isFullStage) HoloVoiceTokens.GlassSurfaceSubtle else HoloVoiceTokens.GlassSurface)
                .border(1.dp, HoloVoiceTokens.GlassBorder, RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .padding(20.dp),
        ) {
            when {
                !state.micPermissionGranted -> {
                    PermissionOnboardingCard(
                        micGranted = state.micPermissionGranted,
                        cameraGranted = state.cameraPermissionGranted,
                        onGrantMic = onRequestMicPermission,
                        onGrantCamera = onRequestCameraPermission,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                state.connectionStatus == ConnectionStatus.ON_DEVICE_MODELS_MISSING && interlocutors.isEmpty() -> {
                    ModelsMissingGuideCard(
                        missingCount = state.missingModels.size,
                        onOpenProviders = onOpenProviders,
                        onRefreshModels = onRefreshModels,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                interlocutors.isEmpty() -> {
                    ListeningReadyEmptyCard(
                        cameraGranted = state.cameraPermissionGranted,
                        onGrantCamera = onRequestCameraPermission,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                else -> {
                    val sortedVisible = inFovSpeakers.sortedBy { state.projections[it.id]?.relativeAzimuthDeg ?: 0f }
                    val alignment = if (anchoringMode == AnchoringMode.PERIPHERAL_HUD) {
                        Alignment.BottomCenter
                    } else {
                        Alignment.Center
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(alignment),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (sortedVisible.isEmpty()) {
                            Text(
                                text = "${stringResource(R.string.spatial_off_fov_left)} / ${stringResource(R.string.spatial_off_fov_right)}",
                                style = HoloVoiceTokens.TranslationBody,
                                color = HoloVoiceTokens.TextSecondary,
                            )
                        } else {
                            sortedVisible.take(3).forEach { speaker ->
                                SpeakerAnchorCaptionCard(
                                    speaker = speaker,
                                    projection = state.projections[speaker.id],
                                    caption = state.latestCaptionForSpeaker(speaker.id),
                                    bilingualEnabled = state.providerConfig.bilingualEnabled,
                                    onPinHere = {
                                        onPinSpeaker(speaker.id)
                                        haptics.confirmAction()
                                    },
                                    onUnpin = { onUnpinSpeaker(speaker.id) },
                                    onRenameQuick = { newName ->
                                        onRenameSpeakerQuick(speaker.id, newName)
                                        haptics.confirmAction()
                                    },
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }
                    }

                    // Left off-FoV directional chevron
                    androidx.compose.animation.AnimatedVisibility(
                        visible = offLeftSpeakers.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        val primary = offLeftSpeakers.maxByOrNull { it.lastSpokeMs } ?: return@AnimatedVisibility
                        PeripheralEdgeChevron(
                            speaker = primary,
                            projection = state.projections[primary.id],
                            isLeft = true,
                            onTurnToSpeaker = { onFocusSpeaker(primary.id) },
                        )
                    }

                    // Right off-FoV directional chevron
                    androidx.compose.animation.AnimatedVisibility(
                        visible = offRightSpeakers.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        val primary = offRightSpeakers.maxByOrNull { it.lastSpokeMs } ?: return@AnimatedVisibility
                        PeripheralEdgeChevron(
                            speaker = primary,
                            projection = state.projections[primary.id],
                            isLeft = false,
                            onTurnToSpeaker = { onFocusSpeaker(primary.id) },
                        )
                    }
                }
            }
        }

        // Subtle Wearer ("ME") Lower-Peripheral Dock with smooth damped RMS meter
        SelfDockedCompactPill(
            selfSpeaker = state.selfSpeaker,
            caption = state.latestCaptionForSpeaker(state.selfSpeaker.id),
            bilingualEnabled = state.providerConfig.bilingualEnabled,
            micRms = state.micRmsLevel,
            vadActive = state.vadActive,
        )
    }
}

@Composable
private fun PermissionOnboardingCard(
    micGranted: Boolean,
    cameraGranted: Boolean,
    onGrantMic: () -> Unit,
    onGrantCamera: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(min = 520.dp, max = 680.dp)
            .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
            .background(HoloVoiceTokens.GlassSurfaceElevated)
            .border(1.5.dp, HoloVoiceTokens.SelfSky.copy(alpha = 0.65f), RoundedCornerShape(HoloVoiceTokens.OuterCorner))
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        Text(
            text = stringResource(R.string.perm_title),
            style = HoloVoiceTokens.TitleSpatial,
            color = HoloVoiceTokens.TextPrimary,
        )
        Text(
            text = stringResource(R.string.perm_subtitle),
            style = HoloVoiceTokens.TranslationBody,
            color = HoloVoiceTokens.TextSecondary,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onGrantMic,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                    contentColor = HoloVoiceTokens.PrimaryCtaContent,
                ),
                leadingIcon = { SpatialGlyph(iconRes = R.drawable.ic_hv_mic) },
            ) {
                Text(
                    text = stringResource(if (micGranted) R.string.perm_mic_granted else R.string.perm_grant_mic),
                    style = HoloVoiceTokens.NameplateLabel,
                    maxLines = 1,
                )
            }
            Button(
                onClick = onGrantCamera,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = HoloVoiceTokens.SlateGlassChip,
                    contentColor = HoloVoiceTokens.ChipTextLight,
                ),
                leadingIcon = { SpatialGlyph(iconRes = R.drawable.ic_hv_camera) },
            ) {
                Text(
                    text = stringResource(if (cameraGranted) R.string.perm_camera_granted else R.string.perm_grant_camera),
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }
        }
        Text(
            text = stringResource(R.string.perm_camera_optional_hint),
            style = HoloVoiceTokens.MetadataLabel,
            color = HoloVoiceTokens.TextMetadata,
        )
    }
}

@Composable
private fun ModelsMissingGuideCard(
    missingCount: Int,
    onOpenProviders: () -> Unit,
    onRefreshModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(min = 520.dp, max = 680.dp)
            .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
            .background(HoloVoiceTokens.GlassSurfaceElevated)
            .border(1.5.dp, HoloVoiceTokens.AttentionAmber.copy(alpha = 0.65f), RoundedCornerShape(HoloVoiceTokens.OuterCorner))
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        Text(
            text = stringResource(R.string.spatial_models_missing_title),
            style = HoloVoiceTokens.TitleSpatial,
            color = HoloVoiceTokens.AttentionAmber,
        )
        Text(
            text = "${stringResource(R.string.spatial_models_missing_hint)} ($missingCount)",
            style = HoloVoiceTokens.TranslationBody,
            color = HoloVoiceTokens.TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
            Button(
                onClick = onOpenProviders,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                    contentColor = HoloVoiceTokens.PrimaryCtaContent,
                ),
                leadingIcon = { SpatialGlyph(iconRes = R.drawable.ic_hv_settings) },
            ) {
                Text(text = stringResource(R.string.action_providers), style = HoloVoiceTokens.NameplateLabel)
            }
            Button(
                onClick = onRefreshModels,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = HoloVoiceTokens.SlateGlassChip,
                    contentColor = HoloVoiceTokens.ChipTextLight,
                ),
            ) {
                Text(text = stringResource(R.string.tier_on_device), style = HoloVoiceTokens.MetadataLabel)
            }
        }
    }
}

@Composable
private fun ListeningReadyEmptyCard(
    cameraGranted: Boolean,
    onGrantCamera: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(min = 480.dp, max = 640.dp)
            .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
            .background(HoloVoiceTokens.GlassSurfaceElevated)
            .border(1.dp, HoloVoiceTokens.GlassBorderActive, RoundedCornerShape(HoloVoiceTokens.OuterCorner))
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(HoloVoiceTokens.LiveEmerald),
        )
        Text(
            text = stringResource(R.string.spatial_waiting_title),
            style = HoloVoiceTokens.TitleSpatial,
            color = HoloVoiceTokens.TextPrimary,
        )
        Text(
            text = stringResource(R.string.spatial_waiting_subtitle),
            style = HoloVoiceTokens.TranslationBody,
            color = HoloVoiceTokens.TextSecondary,
        )
        if (!cameraGranted) {
            Button(
                onClick = onGrantCamera,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = HoloVoiceTokens.SlateGlassChip,
                    contentColor = HoloVoiceTokens.ChipTextLight,
                ),
                leadingIcon = { SpatialGlyph(iconRes = R.drawable.ic_hv_camera) },
            ) {
                Text(text = stringResource(R.string.perm_grant_camera), style = HoloVoiceTokens.MetadataLabel)
            }
        }
    }
}

@Composable
private fun SpeakerAnchorCaptionCard(
    speaker: SpeakerProfile,
    projection: SpeakerProjection?,
    caption: CaptionSegment?,
    bilingualEnabled: Boolean,
    onPinHere: () -> Unit,
    onUnpin: () -> Unit,
    onRenameQuick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = HoloVoiceTokens.parseSpeakerColor(speaker.colorHex)
    val isLive = speaker.active || (caption != null && !caption.isFinal)
    val borderColor by animateColorAsState(
        targetValue = if (isLive) accent.copy(alpha = 0.90f) else HoloVoiceTokens.GlassBorder,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "cardBorder",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isLive) 2.dp else 1.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "cardBorderW",
    )
    val azText = projection?.let { "${it.relativeAzimuthDeg.toInt()}°" } ?: "${speaker.anchor.azimuthDeg.toInt()}°"
    val distText = String.format(Locale.US, "%.1fm", speaker.anchor.distanceM)

    var inlineRenameOpen by remember(speaker.id) { mutableStateOf(false) }
    var renameDraft by remember(speaker.id, speaker.name) { mutableStateOf(speaker.name) }

    Column(
        modifier = modifier
            .widthIn(min = 300.dp, max = 460.dp)
            .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .background(if (isLive) HoloVoiceTokens.GlassSurfaceElevated else HoloVoiceTokens.GlassSurfaceSubtle)
            .border(width = borderWidth, color = borderColor, shape = RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        // Speaker Color Badge + Name + 1-Pinch Gaze-Pin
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
                    text = "$azText · $distText · ${(speaker.confidence * 100).toInt()}%",
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 1,
                )
            }

            Button(
                onClick = if (speaker.anchor.pinned) onUnpin else onPinHere,
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (speaker.anchor.pinned) accent.copy(alpha = 0.28f) else HoloVoiceTokens.SlateGlassChip,
                    contentColor = if (speaker.anchor.pinned) accent else HoloVoiceTokens.ChipTextLight,
                ),
                leadingIcon = {
                    SpatialGlyph(iconRes = R.drawable.ic_hv_pin, glyphSize = HoloVoiceTokens.GlyphSmall)
                },
            ) {
                Text(
                    text = stringResource(if (speaker.anchor.pinned) R.string.spatial_pinned else R.string.spatial_pin_here),
                    style = HoloVoiceTokens.MetadataLabel,
                    maxLines = 1,
                )
            }
        }

        // Simultaneous Original Text + Real-Time Translation (Galgame/MR high-contrast readability)
        if (caption == null) {
            Text(
                text = stringResource(R.string.galgame_streaming),
                style = HoloVoiceTokens.CaptionPartial,
                color = HoloVoiceTokens.TextMetadata,
                maxLines = 2,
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
                    color = accent.copy(alpha = 0.94f),
                    maxLines = 3,
                )
            }
        }

        // 1-Pinch Inline Rename ("记住声音 = 张三") directly on the speaker card
        AnimatedVisibility(visible = inlineRenameOpen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                HoloVoiceTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    modifier = Modifier.weight(1f),
                    placeholderText = stringResource(R.string.spatial_rename_hint),
                    singleLine = true,
                )
                Button(
                    onClick = {
                        val cleaned = renameDraft.trim()
                        if (cleaned.isNotEmpty()) {
                            onRenameQuick(cleaned)
                        }
                        inlineRenameOpen = false
                    },
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                        contentColor = HoloVoiceTokens.PrimaryCtaContent,
                    ),
                ) {
                    Text(text = stringResource(R.string.spatial_save_name), style = HoloVoiceTokens.MetadataLabel)
                }
            }
        }

        if (!inlineRenameOpen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                Button(
                    onClick = {
                        renameDraft = speaker.name
                        inlineRenameOpen = true
                    },
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.SlateGlassChip,
                        contentColor = HoloVoiceTokens.ChipTextLight,
                    ),
                    leadingIcon = {
                        SpatialGlyph(iconRes = R.drawable.ic_hv_voiceprint, glyphSize = HoloVoiceTokens.GlyphSmall)
                    },
                ) {
                    Text(
                        text = stringResource(R.string.spatial_remember_voice),
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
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
            containerColor = accent.copy(alpha = 0.30f),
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
    vadActive: Boolean,
) {
    val smoothRms by animateFloatAsState(
        targetValue = micRms.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "selfRms",
    )
    val dotColor by animateColorAsState(
        targetValue = if (vadActive) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.SelfSky,
        label = "selfDot",
    )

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
                    .background(dotColor),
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
                text = caption?.text ?: stringResource(R.string.spatial_self_waiting),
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

        // Compact smooth live microphone energy bar
        Box(
            modifier = Modifier
                .width(72.dp)
                .height(10.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                .background(HoloVoiceTokens.GlassSurfaceSubtle),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(smoothRms.coerceAtLeast(0.06f))
                    .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                    .background(dotColor),
            )
        }
    }
}
