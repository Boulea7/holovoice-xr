package dev.holovoice.xr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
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
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.FovVisibility
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerProjection
import dev.holovoice.xr.spatial.AnchoringMode
import dev.holovoice.xr.spatial.FaceTrackingSensorState
import dev.holovoice.xr.spatial.RadialSeatPreset
import dev.holovoice.xr.state.HoloVoiceUiState
import kotlin.math.abs
import kotlin.math.log10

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
    onSelectAnchoringMode: (AnchoringMode) -> Unit,
    onPinSpeaker: (String) -> Unit,
    onUnpinSpeaker: (String) -> Unit,
    onAssignRadialSeat: (String, RadialSeatPreset) -> Unit,
    onRenameSpeakerQuick: (String, String) -> Unit,
    onFocusSpeaker: (String) -> Unit,
    onCapture: () -> Unit,
    onOpenProviders: () -> Unit,
    onRefreshModels: () -> Unit,
    onOpenAppSettings: () -> Unit,
    isFullStage: Boolean = false,
) {
    val haptics = rememberHoloVoiceHaptics()
    if (state.headlineCaption == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CaptionWelcome(state, onCapture, onOpenProviders, onRefreshModels, isFullStage, onOpenAppSettings)
        }
        return
    }
    val interlocutors = state.activeInterlocutors.filter { state.latestCaptionForSpeaker(it.id) != null }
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
        var editingPlacement by remember { mutableStateOf(false) }
        if (interlocutors.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CaptionButton(R.string.caption_placement, { editingPlacement = !editingPlacement })
                if (editingPlacement) {
                    listOf(AnchoringMode.AUTO_FACE_STAGE to R.string.anchor_mode_face,
                        AnchoringMode.GAZE_PIN to R.string.anchor_mode_gaze,
                        AnchoringMode.RADIAL_SEAT_MAP to R.string.anchor_mode_seat,
                        AnchoringMode.PERIPHERAL_HUD to R.string.anchor_mode_hud).forEach { (mode, label) ->
                        CaptionButton(label, {
                            onSelectAnchoringMode(mode)
                            editingPlacement = mode == AnchoringMode.RADIAL_SEAT_MAP
                        }, primary = mode == anchoringMode, isSelected = mode == anchoringMode)
                    }
                } else if (anchoringMode == AnchoringMode.AUTO_FACE_STAGE) {
                    val label = when {
                        !state.cameraPermissionGranted -> R.string.face_status_perm
                        faceSensorState == FaceTrackingSensorState.ACTIVE_STAGE -> R.string.face_status_active
                        else -> R.string.face_status_fallback
                    }
                    Text(stringResource(label), style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextSecondary)
                }
            }
        }

        // Quick Radial Seat Map Panel (9 / 10 / 12 / 2 / 3 o'clock meeting assignment)
        AnimatedVisibility(
            visible = editingPlacement && anchoringMode == AnchoringMode.RADIAL_SEAT_MAP && interlocutors.isNotEmpty(),
            enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner), HoloVoiceTokens.GlassSurfaceElevated, 3.dp)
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
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                ) {
                    interlocutors.take(4).forEach { spk ->
                        val picked = activeSeatSpeaker?.id == spk.id
                        val accent = HoloVoiceTokens.parseSpeakerColor(
                            speakerDisplayHex(state, spk.id, spk.colorHex, state.appearance),
                        )
                        Button(
                            onClick = { selectedSeatSpeakerId = spk.id },
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin)
                                .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner),
                                    if (picked) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurface)
                                .semantics { selected = picked },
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
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin)
                                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner),
                                        if (isCurrent) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurface)
                                    .semantics { selected = isCurrent },
                                size = ButtonDefaults.Small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.Transparent,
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

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(if (isFullStage) Color.Transparent else HoloVoiceTokens.GlassSurface)
                .padding(20.dp),
        ) {
            if (interlocutors.isNotEmpty()) {
                val sortedVisible = inFovSpeakers.sortedBy { state.projections[it.id]?.relativeAzimuthDeg ?: 0f }
                // T01/T02: one rich galgame card per active interlocutor (cap 4), each carrying
                // its live bilingual line and its own recent-turn backlog.
                val stageCards = StageCardPresentation.selectCards(state)
                val cardHistoryBySpeaker = stageCards.associate { it.speakerId to it.history }
                val card: @Composable (SpeakerProfile, Modifier) -> Unit = { speaker, placement ->
                    SpeakerAnchorCaptionCard(
                        speaker = speaker,
                        projection = state.projections[speaker.id],
                        caption = state.latestCaptionForSpeaker(speaker.id),
                        history = cardHistoryBySpeaker[speaker.id].orEmpty(),
                        bilingualEnabled = state.providerConfig.bilingualEnabled,
                        appearance = state.appearance,
                        accentHex = speakerDisplayHex(
                            state, speaker.id, speaker.colorHex, state.appearance,
                        ),
                        onPinHere = { onPinSpeaker(speaker.id); haptics.confirmAction() },
                        onUnpin = { onUnpinSpeaker(speaker.id) },
                        onRenameQuick = { name -> onRenameSpeakerQuick(speaker.id, name); haptics.confirmAction() },
                        modifier = placement,
                    )
                }
                if (isFullStage && anchoringMode != AnchoringMode.PERIPHERAL_HUD) {
                    // T02: every in-FoV mapped speaker gets a card anchored near their projected
                    // face/seat position; off-FoV speakers are handled by the edge chevrons below.
                    stageCards.forEach { stageCard ->
                        val visibility = state.projections[stageCard.speakerId]?.visibility ?: FovVisibility.IN_FOV
                        if (visibility != FovVisibility.IN_FOV) return@forEach
                        val speaker = state.speakers.firstOrNull { it.id == stageCard.speakerId }
                            ?: return@forEach
                        val projection = state.projections[stageCard.speakerId]
                        val alignment = BiasAbsoluteAlignment(
                            ((projection?.normalizedX ?: 0.5f) * 2 - 1).coerceIn(-1f, 1f),
                            ((projection?.normalizedY ?: 0.6f) * 2 - 1).coerceIn(-1f, 1f),
                        )
                        card(speaker, Modifier.align(alignment).widthIn(max = 400.dp))
                    }
                } else {
                    val alignment = if (anchoringMode == AnchoringMode.PERIPHERAL_HUD) Alignment.BottomCenter else Alignment.Center
                    Row(modifier = Modifier.fillMaxWidth().align(alignment),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically) {
                        sortedVisible.take(3).forEach { speaker -> card(speaker, Modifier.weight(1f, fill = false)) }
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
                        accent = HoloVoiceTokens.parseSpeakerColor(
                            speakerDisplayHex(state, primary.id, primary.colorHex, state.appearance),
                        ),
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
                        accent = HoloVoiceTokens.parseSpeakerColor(
                            speakerDisplayHex(state, primary.id, primary.colorHex, state.appearance),
                        ),
                        isLeft = false,
                        onTurnToSpeaker = { onFocusSpeaker(primary.id) },
                    )
                }
            }
        }

        // Subtle Wearer ("ME") Lower-Peripheral Dock with smooth damped RMS meter
        state.latestCaptionForSpeaker(state.selfSpeaker.id)?.let { caption ->
            val localInput = state.micStreaming && state.activeComputeTier != ComputeTier.PHONE_COMPANION
            SelfDockedCompactPill(
                selfSpeaker = state.selfSpeaker,
                caption = caption,
                bilingualEnabled = state.providerConfig.bilingualEnabled,
                micRms = state.micRmsLevel.takeIf { localInput },
                vadActive = localInput && state.vadActive,
            )
        }
    }
}

@Composable
private fun CaptionWelcome(
    state: HoloVoiceUiState,
    onCapture: () -> Unit,
    onOpenProviders: () -> Unit,
    onRefreshModels: () -> Unit,
    isFullStage: Boolean,
    onOpenAppSettings: () -> Unit,
) {
    val offline = state.activeComputeTier == ComputeTier.ON_DEVICE_OFFLINE
    val missing = offline && !state.modelStatus.ready && !state.loadingModels
    val failed = state.connectionStatus == ConnectionStatus.ERROR
    val active = state.micStreaming || (state.sessionRequested && state.phoneAudioReceived)
    val title = when {
        missing -> R.string.spatial_models_missing_title
        failed -> R.string.status_error
        active -> R.string.spatial_waiting_title
        state.sessionRequested && state.activeComputeTier == ComputeTier.PHONE_COMPANION -> R.string.caption_wait_phone
        state.sessionRequested -> R.string.caption_starting
        else -> R.string.spatial_mr_title
    }
    val detail = captionFeedback(state) ?: when {
        missing -> stringResource(R.string.spatial_models_missing_hint)
        active -> stringResource(R.string.spatial_waiting_subtitle)
        state.sessionRequested -> captureSourceLabel(state)
        else -> stringResource(R.string.caption_start_hint)
    }
    val tile = RoundedCornerShape(23.dp)
    Column(
        modifier = Modifier.widthIn(max = 590.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(if (isFullStage) HoloVoiceTokens.GlassSurface else Color.Transparent)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(80.dp)
                .spatialGlass(tile, if (active) HoloVoiceTokens.LiveEmeraldContainer else HoloVoiceTokens.GlassSurface, 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            SpatialGlyph(
                if (missing || failed) R.drawable.ic_hv_settings else R.drawable.ic_hv_mic,
                tint = if (active) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.TextPrimary,
                glyphSize = 37.dp,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(title), style = HoloVoiceTokens.TitleSpatial.copy(fontSize = 34.sp, lineHeight = 42.sp),
            color = HoloVoiceTokens.TextPrimary, textAlign = TextAlign.Center,
        )
        Text(
            detail, style = HoloVoiceTokens.TranslationBody, color = HoloVoiceTokens.TextSecondary,
            textAlign = TextAlign.Center, maxLines = 4,
        )
        // T09: prominent recovery card when microphone permission is missing/denied (the main
        // CTA below still retries the runtime request; this card routes to system settings).
        val micRecovery = !state.micPermissionGranted &&
            state.activeComputeTier != ComputeTier.PHONE_COMPANION
        if (micRecovery) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                    .background(HoloVoiceTokens.DangerRoseContainer)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.onboarding_recovery_title),
                    style = HoloVoiceTokens.NameplateLabel,
                    color = HoloVoiceTokens.DangerRose,
                )
                Text(
                    text = stringResource(R.string.perm_access_disabled_hint),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextSecondary,
                )
                CaptionButton(R.string.perm_system_settings, onOpenAppSettings)
            }
        }
        if (active) MicLevel(state.micRmsLevel)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (missing) {
                CaptionButton(R.string.action_providers, onOpenProviders, primary = true)
                CaptionButton(R.string.caption_recheck, onRefreshModels)
            } else {
                CaptionButton(captureActionLabel(state), onCapture, primary = true)
                if (failed) CaptionButton(R.string.action_providers, onOpenProviders)
            }
        }
    }
}

internal fun micLevelFraction(rms: Float): Float {
    if (!rms.isFinite() || rms <= 0f) return 0f
    return ((20f * log10(rms) + 54f) / 54f).coerceIn(0f, 1f)
}

@Composable
private fun MicLevel(rms: Float) {
    val fraction = micLevelFraction(rms)
    val label = stringResource(R.string.caption_input_level)
    val level by animateFloatAsState(fraction, animationSpec = androidx.compose.animation.core.tween(90), label = "inputLevel")
    Canvas(
        modifier = Modifier.width(76.dp).height(8.dp).semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        },
    ) {
        val gap = 3.dp.toPx()
        val count = 10
        val barWidth = (size.width - (count - 1) * gap) / count
        val round = CornerRadius(2.dp.toPx())
        repeat(count) { index ->
            val left = Offset(index * (barWidth + gap), 0f)
            drawRoundRect(HoloVoiceTokens.SlateGlassChip, left, Size(barWidth, size.height), round)
            val fill = (level * count - index).coerceIn(0f, 1f)
            if (fill > 0f) drawRoundRect(HoloVoiceTokens.LiveEmerald, left, Size(barWidth * fill, size.height), round)
        }
    }
}

@Composable
private fun SpeakerAnchorCaptionCard(
    speaker: SpeakerProfile,
    projection: SpeakerProjection?,
    caption: CaptionSegment?,
    history: List<CaptionSegment> = emptyList(),
    bilingualEnabled: Boolean,
    appearance: CaptionAppearanceSettings = CaptionAppearanceSettings(),
    accentHex: String? = null,
    onPinHere: () -> Unit,
    onUnpin: () -> Unit,
    onRenameQuick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = HoloVoiceTokens.parseSpeakerColor(accentHex ?: speaker.colorHex)
    val isLive = speaker.active || (caption != null && !caption.isFinal)
    val direction = projection?.let {
        when {
            it.relativeAzimuthDeg < -12f -> R.string.caption_direction_left
            it.relativeAzimuthDeg > 12f -> R.string.caption_direction_right
            else -> R.string.caption_direction_front
        }
    }
    var showSpeakerActions by remember(speaker.id) { mutableStateOf(false) }

    var inlineRenameOpen by remember(speaker.id) { mutableStateOf(false) }
    var renameDraft by remember(speaker.id, speaker.name) { mutableStateOf(speaker.name) }

    // T01: galgame-style character-by-character reveal on the anchored card (streaming chase +
    // finalized typewriter), shared with the Dialogue mode frame; T11 reduce-motion reveals all.
    val reveal = rememberCaptionReveal(caption, reduceMotion = appearance.reduceMotion)

    Column(
        modifier = modifier
            .widthIn(min = 300.dp, max = 460.dp)
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner),
                appearance.surfaceColor(
                    if (isLive) HoloVoiceTokens.GlassSurfaceElevated else HoloVoiceTokens.GlassSurfaceSubtle,
                ))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        // Speaker Color Crest + Nameplate + 1-Pinch Gaze-Pin
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = (speaker.name.firstOrNull() ?: 'H').uppercase(),
                    style = HoloVoiceTokens.TitleSpatial.copy(fontSize = 18.sp, lineHeight = 22.sp),
                    color = HoloVoiceTokens.TextPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = speaker.name,
                    style = HoloVoiceTokens.NameplateLabel,
                    color = accent,
                    maxLines = 1,
                )
                if (direction != null) {
                    Text(stringResource(direction), style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextMetadata)
                }
            }

            CaptionIconButton(R.string.caption_speaker_options, R.drawable.ic_hv_settings, showSpeakerActions) {
                showSpeakerActions = !showSpeakerActions
                if (!showSpeakerActions) inlineRenameOpen = false
            }
        }

        // Galgame performance: typewriter original text + simultaneous real-time translation.
        if (caption == null) {
            Text(
                text = stringResource(R.string.galgame_streaming),
                style = HoloVoiceTokens.CaptionPartial,
                color = HoloVoiceTokens.TextMetadata,
                maxLines = 2,
            )
        } else {
            val streaming = !caption.isFinal
            Text(
                text = reveal.displayedText() + if (streaming) " ▌" else "",
                style = if (caption.isFinal) {
                    HoloVoiceTokens.CaptionGalgame.copy(
                        fontSize = appearance.captionFontSizeSp(20f).sp,
                        lineHeight = appearance.captionLineHeightSp(28f).sp,
                    )
                } else {
                    HoloVoiceTokens.CaptionPartial.copy(
                        fontSize = appearance.captionFontSizeSp(18f).sp,
                        lineHeight = appearance.captionLineHeightSp(26f).sp,
                    )
                },
                color = appearance.primaryTextColor(
                    if (caption.isFinal) HoloVoiceTokens.TextPrimary else HoloVoiceTokens.TextSecondary,
                ),
                maxLines = 4,
            )
            if (bilingualEnabled && !caption.translation.isNullOrBlank()) {
                Text(
                    text = caption.translation,
                    style = HoloVoiceTokens.TranslationBody.copy(
                        fontSize = appearance.captionFontSizeSp(17f).sp,
                        lineHeight = appearance.captionLineHeightSp(24f).sp,
                    ),
                    color = accent.copy(alpha = 0.94f),
                    maxLines = 3,
                )
            }
        }

        // On-card history backlog: this speaker's recent finalized bilingual turns stay next to them.
        if (history.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                    .background(HoloVoiceTokens.GlassSurfaceSubtle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.spatial_card_history),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 1,
                )
                history.forEach { old ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 5.dp)
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(accent.copy(alpha = 0.7f)),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = old.text,
                                style = HoloVoiceTokens.MetadataLabel.copy(
                                    fontSize = appearance.captionFontSizeSp(14f).sp,
                                    lineHeight = appearance.captionLineHeightSp(20f).sp,
                                ),
                                color = HoloVoiceTokens.TextSecondary,
                                maxLines = 2,
                            )
                            if (bilingualEnabled && !old.translation.isNullOrBlank()) {
                                Text(
                                    text = old.translation,
                                    style = HoloVoiceTokens.MetadataLabel.copy(
                                        fontSize = appearance.captionFontSizeSp(14f).sp,
                                        lineHeight = appearance.captionLineHeightSp(20f).sp,
                                    ),
                                    color = HoloVoiceTokens.TextMetadata,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }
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

        if (showSpeakerActions && !inlineRenameOpen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                CaptionButton(
                    if (speaker.anchor.pinned) R.string.spatial_unpin else R.string.spatial_pin_here,
                    if (speaker.anchor.pinned) onUnpin else onPinHere,
                )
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
    accent: Color,
    isLeft: Boolean,
    onTurnToSpeaker: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
    caption: CaptionSegment,
    bilingualEnabled: Boolean,
    micRms: Float?,
    vadActive: Boolean,
) {
    val smoothRms by animateFloatAsState(
        targetValue = (micRms ?: 0f).coerceIn(0f, 1f),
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
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner), HoloVoiceTokens.SelfSkyContainer)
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
                text = caption.text,
                style = if (caption.isFinal) HoloVoiceTokens.TranslationBody else HoloVoiceTokens.CaptionPartial,
                color = HoloVoiceTokens.TextPrimary,
                maxLines = 2,
            )
            if (bilingualEnabled && !caption.translation.isNullOrBlank()) {
                Text(
                    text = caption.translation,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextSecondary,
                    maxLines = 1,
                )
            }
        }

        // Compact smooth live microphone energy bar
        if (micRms != null) Box(
            modifier = Modifier
                .width(72.dp)
                .height(10.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                .background(HoloVoiceTokens.GlassSurfaceSubtle),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(micLevelFraction(smoothRms))
                    .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                    .background(dotColor),
            )
        }
    }
}
