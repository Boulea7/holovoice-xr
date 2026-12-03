package dev.holovoice.xr.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.hooks.HoloVoiceOsHooks
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.platform.LaunchActivity
import dev.holovoice.xr.spatial.SpatialAnchoringCoordinator
import dev.holovoice.xr.state.HoloVoiceController
import dev.holovoice.xr.state.HoloVoiceUiState
import kotlinx.coroutines.launch

@Composable
fun HoloVoiceMainWindow(
    controller: HoloVoiceController,
    spatial: SpatialAnchoringCoordinator = SpatialAnchoringCoordinator.shared,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val anchoringMode by spatial.anchoringMode.collectAsState()
    val companionModalOpen by spatial.companionModalOpen.collectAsState()
    val cameraFaceState by spatial.cameraFaceState.collectAsState()

    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val onCapture = {
        if (state.sessionRequested || state.micStreaming) controller.stopSession()
        else controller.startCaptions(LaunchActivity::requestMicrophonePermission)
    }
    val hasCaptions = state.headlineCaption != null

    Box(modifier = modifier.fillMaxSize().clip(RoundedCornerShape(28.dp)).background(HoloVoiceTokens.Window)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.app_name), modifier = Modifier.weight(1f),
                    style = HoloVoiceTokens.TitleSpatial, color = HoloVoiceTokens.TextPrimary)
                Row(modifier = Modifier.clip(RoundedCornerShape(32.dp)).background(HoloVoiceTokens.SlateGlassChip)
                    .padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(DisplayMode.SPATIAL_MR to R.string.mode_spatial_mr,
                        DisplayMode.GALGAME_VN to R.string.mode_galgame_vn,
                        DisplayMode.FEISHU_CALM to R.string.mode_feishu_calm).forEach { (mode, label) ->
                        val active = state.displayMode == mode
                        Button(onClick = { controller.switchMode(mode) },
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin).semantics { selected = active },
                            size = ButtonDefaults.Small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (active) Color.White else Color.Transparent,
                                contentColor = if (active) HoloVoiceTokens.TextPrimary else HoloVoiceTokens.TextMetadata,
                            )) { Text(stringResource(label), style = HoloVoiceTokens.NameplateLabel) }
                    }
                }
                CaptionIconButton(
                    label = R.string.caption_options,
                    glyph = R.drawable.ic_hv_settings,
                    active = state.optionsOpen,
                    onClick = { controller.setOptionsOpen(!state.optionsOpen) },
                )
            }
            if (state.optionsOpen) {
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                        .background(HoloVoiceTokens.GlassSurfaceElevated).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(captureSourceLabel(state), style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary, modifier = Modifier.padding(horizontal = 10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CaptionButton(R.string.action_providers, { controller.setOptionsOpen(false)
                            controller.openProviderModal() })
                        CaptionButton(if (state.providerConfig.bilingualEnabled) R.string.action_bilingual_on
                            else R.string.action_bilingual_off, controller::toggleBilingual)
                        CaptionButton(R.string.action_register_voice, { controller.setOptionsOpen(false)
                            controller.openVoiceprintModal() })
                        CaptionButton(R.string.action_phone_companion, { controller.setOptionsOpen(false)
                            spatial.openCompanionModal(controller) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CaptionButton(R.string.action_popout_transcript, { controller.setOptionsOpen(false)
                            HoloVoiceOsHooks.openDetachedTranscriptWindow(context) })
                        CaptionButton(R.string.action_full_stage, { controller.setOptionsOpen(false)
                            uiScope.launch { HoloVoiceOsHooks.openFullMrStage(context) } })
                        if (!state.cameraPermissionGranted) {
                            CaptionButton(R.string.perm_grant_camera, { LaunchActivity.requestCameraPermission() })
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                AnimatedContent(
                    modifier = Modifier.fillMaxSize(),
                    targetState = state.displayMode,
                    transitionSpec = {
                        fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) togetherWith
                            fadeOut(spring(stiffness = Spring.StiffnessMedium))
                    },
                    label = "modeTransition",
                ) { mode ->
                    when (mode) {
                        DisplayMode.SPATIAL_MR -> SpatialMrCaptionsView(
                            state = state,
                            anchoringMode = anchoringMode,
                            faceSensorState = cameraFaceState,
                            onSelectAnchoringMode = { spatial.setAnchoringMode(it, controller) },
                            onPinSpeaker = { spatial.pinSpeakerAtPreferredRay(it, controller) },
                            onUnpinSpeaker = controller::unpinSpeaker,
                            onAssignRadialSeat = { speakerId, preset ->
                                spatial.assignRadialSeat(speakerId, preset, controller)
                            },
                            onRenameSpeakerQuick = controller::renameSpeakerQuick,
                            onFocusSpeaker = controller::focusSpeaker,
                            onCapture = onCapture,
                            onOpenProviders = controller::openProviderModal,
                            onRefreshModels = controller::refreshOnDeviceModels,
                        )

                        DisplayMode.GALGAME_VN -> GalgameNovelModeView(
                            state = state,
                            onToggleBacklog = controller::toggleGalgameBacklog,
                        )

                        DisplayMode.FEISHU_CALM -> FeishuCalmTranscriptView(
                            state = state,
                            onToggleDrawer = controller::toggleTranscriptDrawer,
                            onUpdateSearch = controller::updateSearchQuery,
                            onSelectSpeakerFilter = controller::selectSpeakerFilter,
                            onToggleSelfOnly = controller::toggleSelfOnlyFilter,
                            onOpenRename = controller::openRenameSpeaker,
                            onUpdateRenameDraft = controller::updateRenameDraft,
                            onCommitRename = controller::commitRenameSpeaker,
                            onCancelRename = controller::cancelRenameSpeaker,
                            onExport = controller::exportTranscript,
                            onCloseExportPreview = controller::closeExportPreview,
                        )
                    }
                }
            }
            if (hasCaptions || state.displayMode != DisplayMode.SPATIAL_MR) {
                Row(modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(captureSourceLabel(state), modifier = Modifier.weight(1f),
                        style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextMetadata)
                    CaptionButton(captureActionLabel(state), onCapture, primary = true, icon = R.drawable.ic_hv_mic)
                }
            }
        }

        // Full-lifecycle modals with smooth spring + fade entrance/exit
        val modalEnter = fadeIn(tween(180)) + scaleIn(
            initialScale = 0.96f,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 400f),
        )
        val modalExit = fadeOut(tween(150)) + scaleOut(targetScale = 0.97f)

        AnimatedVisibility(
            visible = state.voiceprintModal.open,
            enter = modalEnter,
            exit = modalExit,
        ) {
            VoiceprintOnboardingSheet(
                state = state,
                onStartRecording = controller::startVoiceprintEnrollment,
                onResetVoiceprint = controller::resetVoiceprint,
                onClose = controller::closeVoiceprintModal,
            )
        }

        AnimatedVisibility(
            visible = state.providerModal.open,
            enter = modalEnter,
            exit = modalExit,
        ) {
            ProviderSettingsSheet(
                state = state,
                onUpdateDraft = controller::updateProviderDraft,
                onSelectDiscoveredDaemon = controller::selectDiscoveredDaemon,
                onApply = controller::applyProviderModal,
                onClose = controller::closeProviderModal,
            )
        }

        AnimatedVisibility(
            visible = companionModalOpen,
            enter = modalEnter,
            exit = modalExit,
        ) {
            PhoneCompanionQrSheet(
                state = state,
                onRefreshUrl = controller::refreshPhoneCompanionPairingUrl,
                onSwitchToCompanionTier = {
                    controller.setComputeTier(ComputeTier.PHONE_COMPANION)
                    spatial.closeCompanionModal()
                },
                onClose = spatial::closeCompanionModal,
            )
        }
    }
}

@Composable
internal fun CaptionIconButton(
    label: Int,
    glyph: Int,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val shape = RoundedCornerShape(18.dp)
    val strongOutline = focused || hovered
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(HoloVoiceTokens.HitMin)
            .semantics { selected = active }
            .border(if (strongOutline) 2.dp else 1.dp,
                if (strongOutline) HoloVoiceTokens.SelfSky else HoloVoiceTokens.GlassBorder, shape),
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (active) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurface,
            contentColor = HoloVoiceTokens.TextPrimary,
        ),
        interactionSource = interactions,
    ) {
        SpatialGlyph(glyph, contentDescription = stringResource(label), glyphSize = 23.dp)
    }
}

@Composable
internal fun CaptionButton(
    label: Int,
    onClick: () -> Unit,
    primary: Boolean = false,
    icon: Int? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val outline = if (focused || hovered) {
        Modifier.border(2.dp, HoloVoiceTokens.SelfSky, RoundedCornerShape(HoloVoiceTokens.PillCorner))
    } else Modifier
    Button(onClick = onClick, size = ButtonDefaults.Regular,
        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin).then(outline),
        interactionSource = interactions,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) HoloVoiceTokens.PrimaryCtaContainer else HoloVoiceTokens.SlateGlassChip,
            contentColor = if (primary) HoloVoiceTokens.PrimaryCtaContent else HoloVoiceTokens.ChipTextLight,
        ),
        leadingIcon = icon?.let { resource -> { SpatialGlyph(iconRes = resource) } },
    ) {
        Text(stringResource(label), style = HoloVoiceTokens.NameplateLabel, maxLines = 1)
    }
}

internal fun captureActionLabel(state: HoloVoiceUiState): Int = when {
    state.sessionRequested || state.micStreaming -> R.string.caption_pause
    !state.micPermissionGranted && state.activeComputeTier != ComputeTier.PHONE_COMPANION -> R.string.perm_grant_mic
    else -> R.string.caption_start
}

@Composable
internal fun captureSourceLabel(state: HoloVoiceUiState): String {
    if (state.headlineCaption != null && state.connectionStatus == ConnectionStatus.ERROR) {
        return state.statusBanner ?: stringResource(R.string.status_error)
    }
    val source = stringResource(HoloVoiceTokens.tierLabelRes(state.activeComputeTier))
    val translation = when {
        !state.providerConfig.bilingualEnabled -> stringResource(R.string.caption_original)
        state.translatorReachable -> stringResource(R.string.caption_translate_to, state.providerConfig.targetLang.uppercase())
        else -> stringResource(R.string.caption_translation_unavailable)
    }
    return stringResource(R.string.caption_source_line, source, translation)
}

@Composable
fun DetachedTranscriptWindow(
    controller: HoloVoiceController,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    Column(
        modifier = modifier
            .fillMaxSize().background(HoloVoiceTokens.Window)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "${stringResource(R.string.app_name)} · ${stringResource(R.string.mode_feishu_calm)}",
                style = HoloVoiceTokens.TitleSpatial,
                color = HoloVoiceTokens.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
                    .background(HoloVoiceTokens.tierContainerColor(state.activeComputeTier))
                    .border(
                        1.dp,
                        HoloVoiceTokens.tierAccentColor(state.activeComputeTier).copy(alpha = 0.5f),
                        RoundedCornerShape(HoloVoiceTokens.PillCorner),
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = stringResource(HoloVoiceTokens.tierLabelRes(state.activeComputeTier)),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.tierAccentColor(state.activeComputeTier),
                )
            }
        }
        FeishuCalmTranscriptView(
            state = state.copy(transcriptDrawerOpen = true),
            onToggleDrawer = {},
            onUpdateSearch = controller::updateSearchQuery,
            onSelectSpeakerFilter = controller::selectSpeakerFilter,
            onToggleSelfOnly = controller::toggleSelfOnlyFilter,
            onOpenRename = controller::openRenameSpeaker,
            onUpdateRenameDraft = controller::updateRenameDraft,
            onCommitRename = controller::commitRenameSpeaker,
            onCancelRename = controller::cancelRenameSpeaker,
            onExport = controller::exportTranscript,
            onCloseExportPreview = controller::closeExportPreview,
            isDetachedWindow = true,
        )
    }
}

/**
 * Passthrough-first Full Space `Stage` (`holovoice_mr_stage`) rendering spatial speaker-anchored
 * bilingual cards directly in physical room space with real cranium face tracking & WorldAnchor pinning.
 */
@Composable
fun FullMrStageContent(
    controller: HoloVoiceController,
    spatial: SpatialAnchoringCoordinator = SpatialAnchoringCoordinator.shared,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val anchoringMode by spatial.anchoringMode.collectAsState()
    val cameraFaceState by spatial.cameraFaceState.collectAsState()

    val onCapture = {
        if (state.sessionRequested || state.micStreaming) controller.stopSession()
        else controller.startCaptions(LaunchActivity::requestMicrophonePermission)
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(28.dp),
    ) {
        if (state.providerModal.open) {
            ProviderSettingsSheet(state, controller::updateProviderDraft, controller::selectDiscoveredDaemon,
                controller::applyProviderModal, controller::closeProviderModal)
            return@Box
        }
        SpatialMrCaptionsView(
            state = state,
            anchoringMode = anchoringMode,
            faceSensorState = cameraFaceState,
            onSelectAnchoringMode = { spatial.setAnchoringMode(it, controller) },
            onPinSpeaker = { spatial.pinSpeakerAtPreferredRay(it, controller) },
            onUnpinSpeaker = controller::unpinSpeaker,
            onAssignRadialSeat = { speakerId, preset ->
                spatial.assignRadialSeat(speakerId, preset, controller)
            },
            onRenameSpeakerQuick = controller::renameSpeakerQuick,
            onFocusSpeaker = controller::focusSpeaker,
            onCapture = onCapture,
            onOpenProviders = controller::openProviderModal,
            onRefreshModels = controller::refreshOnDeviceModels,
            isFullStage = true,
        )
        if (state.headlineCaption != null) {
            Box(Modifier.align(Alignment.TopEnd)) {
                CaptionButton(captureActionLabel(state), onCapture, primary = true)
            }
        }
    }
}
