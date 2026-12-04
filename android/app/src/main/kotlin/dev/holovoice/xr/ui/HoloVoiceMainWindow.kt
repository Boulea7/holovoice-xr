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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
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
import dev.holovoice.xr.models.ModelSetupScreen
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
    // T14 microphone status capsule details overlay.
    var micDetailsOpen by remember { mutableStateOf(false) }
    // T15 speaker management panel.
    var speakerManagerOpen by remember { mutableStateOf(false) }
    // C-T23 / A-T09 in-app offline model setup screen (opened from onboarding or settings).
    var modelSetupOpen by remember { mutableStateOf(false) }
    val onCapture = {
        if (state.sessionRequested || state.micStreaming) controller.stopSession()
        else controller.startCaptions(LaunchActivity::requestMicrophonePermission)
    }
    val hasCaptions = state.headlineCaption != null

    Box(modifier = modifier.fillMaxSize().spatialGlass(RoundedCornerShape(28.dp), HoloVoiceTokens.Window)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val compact = maxWidth < 570.dp
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (compact) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.app_name), modifier = Modifier.weight(1f),
                                style = HoloVoiceTokens.TitleSpatial, color = HoloVoiceTokens.TextPrimary)
                            MicStatusCapsule(state = state, onClick = { micDetailsOpen = true })
                            OptionsControl(state, controller)
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!compact) {
                            Text(stringResource(R.string.app_name), modifier = Modifier.weight(1f),
                                style = HoloVoiceTokens.TitleSpatial, color = HoloVoiceTokens.TextPrimary)
                        }
                        Row(modifier = Modifier.spatialGlass(RoundedCornerShape(32.dp), HoloVoiceTokens.SlateGlassChip, 2.dp)
                            .horizontalScroll(rememberScrollState()).padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf(DisplayMode.SPATIAL_MR to R.string.mode_spatial_mr,
                                DisplayMode.GALGAME_VN to R.string.mode_galgame_vn,
                                DisplayMode.FEISHU_CALM to R.string.mode_feishu_calm).forEach { (mode, label) ->
                                val active = state.displayMode == mode
                                Button(onClick = { controller.switchMode(mode) },
                                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin).then(
                                        if (active) Modifier.spatialGlass(RoundedCornerShape(30.dp), Color.White.copy(alpha = 0.83f), 2.dp)
                                        else Modifier
                                    ).semantics { selected = active },
                                    size = ButtonDefaults.Small,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.Transparent,
                                        contentColor = if (active) HoloVoiceTokens.TextPrimary else HoloVoiceTokens.TextMetadata,
                                    )) { Text(stringResource(label), style = HoloVoiceTokens.NameplateLabel, maxLines = 1) }
                            }
                        }
                        MicStatusCapsule(state = state, onClick = { micDetailsOpen = true })
                        if (!compact) OptionsControl(state, controller)
                    }
                }
            }
            // T10: the gear opens the grouped settings page rendered as an overlay below; the
            // old horizontal quick-button popover is removed (all actions live in the six groups).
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
                            onOpenAppSettings = { LaunchActivity.openAppSettings() },
                        )

                        DisplayMode.GALGAME_VN -> GalgameNovelModeView(
                            state = state,
                            onToggleBacklog = controller::toggleGalgameBacklog,
                            onToggleBookmark = controller::toggleBookmarkSegment,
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
                            onSaveExport = controller::saveExportPreview,
                            onCloseExportPreview = controller::closeExportPreview,
                            onEditCaption = controller::editCaptionText,
                            onOpenSpeakerManagement = { speakerManagerOpen = true },
                        )
                    }
                }
            }
            if (hasCaptions || state.displayMode != DisplayMode.SPATIAL_MR) {
                Row(modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(captionFeedback(state) ?: captureSourceLabel(state),
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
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
                onStartRecording = { controller.startVoiceprintEnrollment(LaunchActivity::requestMicrophonePermission) },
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
                    if (controller.state.value.activeComputeTier != ComputeTier.PHONE_COMPANION) {
                        controller.setComputeTier(ComputeTier.PHONE_COMPANION)
                    }
                    if (!controller.state.value.sessionRequested) controller.startCaptions()
                },
                onOpenPairingCode = {
                    // T13: the six-digit code remains the primary pairing path; jump to the
                    // Speech and translation sheet where the code/token fields live.
                    spatial.closeCompanionModal()
                    controller.openProviderModal()
                },
                onClose = spatial::closeCompanionModal,
            )
        }

        // T14 microphone status capsule details (occupancy, level, routing entry, no-monitor note).
        AnimatedVisibility(
            visible = micDetailsOpen,
            enter = modalEnter,
            exit = modalExit,
        ) {
            MicStatusDetailsOverlay(
                state = state,
                onClose = { micDetailsOpen = false },
            )
        }

        // T15 speaker management (rename / color / merge).
        AnimatedVisibility(
            visible = speakerManagerOpen,
            enter = modalEnter,
            exit = modalExit,
        ) {
            SpeakerManagementSheet(
                state = state,
                onClose = { speakerManagerOpen = false },
                onRename = controller::renameSpeakerQuick,
                onSetColor = controller::setSpeakerColor,
                onMerge = controller::mergeSpeakers,
            )
        }

        // T09 first-launch three-step guide (mic -> optional camera/face -> ready).
        AnimatedVisibility(
            visible = state.onboarding.visible,
            enter = modalEnter,
            exit = modalExit,
        ) {
            OnboardingGuideOverlay(
                state = state,
                onRequestMicrophone = { LaunchActivity.requestMicrophonePermission() },
                onRequestCamera = { LaunchActivity.requestCameraPermission() },
                onSkipCamera = controller::skipOnboardingCamera,
                onNext = controller::advanceOnboarding,
                onStart = { controller.finishOnboarding(startCaptionsAfter = true) },
                onDismiss = { controller.finishOnboarding(startCaptionsAfter = false) },
                onOpenAppSettings = { LaunchActivity.openAppSettings() },
                onRefreshModels = controller::refreshOnDeviceModels,
                onOpenProviders = controller::openProviderModal,
                onOpenModelSetup = { modelSetupOpen = true },
            )
        }

        // T10 grouped settings page (gear); Back is intercepted by SpatialAnchoringCoordinator
        // and closes state.optionsOpen via handleBackDismiss.
        AnimatedVisibility(
            visible = state.optionsOpen,
            enter = modalEnter,
            exit = modalExit,
        ) {
            GroupedSettingsSheet(
                state = state,
                onClose = { controller.setOptionsOpen(false) },
                onToggleBilingual = controller::toggleBilingual,
                onAppearanceChange = { next -> controller.updateAppearance { next } },
                onRecognitionLanguageChange = controller::setRecognitionLanguage,
                onSaveHotwords = controller::saveHotwords,
                onOpenPrivacyPolicy = { HoloVoiceOsHooks.openPrivacyPolicy(context) },
                onAction = { action ->
                    when (action) {
                        SettingsAction.OPEN_PROVIDERS -> {
                            controller.setOptionsOpen(false)
                            controller.openProviderModal()
                        }
                        SettingsAction.OPEN_VOICEPRINT -> {
                            controller.setOptionsOpen(false)
                            controller.openVoiceprintModal()
                        }
                        SettingsAction.OPEN_SPEAKERS -> {
                            controller.setOptionsOpen(false)
                            speakerManagerOpen = true
                        }
                        SettingsAction.OPEN_MODEL_SETUP -> {
                            // Host the self-contained C-T23 screen above the settings sheet;
                            // closing it re-checks the registry so a finished install is picked up.
                            modelSetupOpen = true
                        }
                        SettingsAction.OPEN_COMPANION -> {
                            controller.setOptionsOpen(false)
                            spatial.openCompanionModal(controller)
                        }
                        SettingsAction.OPEN_DETACHED_WINDOW -> {
                            controller.setOptionsOpen(false)
                            HoloVoiceOsHooks.openDetachedTranscriptWindow(context)
                        }
                        SettingsAction.OPEN_FULL_STAGE -> {
                            controller.setOptionsOpen(false)
                            uiScope.launch { HoloVoiceOsHooks.openFullMrStage(context) }
                        }
                        SettingsAction.REQUEST_CAMERA -> LaunchActivity.requestCameraPermission()
                        SettingsAction.OPEN_APP_SETTINGS -> LaunchActivity.openAppSettings()
                        SettingsAction.TOGGLE_BILINGUAL,
                        SettingsAction.OPEN_PRIVACY_SUMMARY,
                        SettingsAction.OPEN_APPEARANCE,
                        SettingsAction.OPEN_RECOGNITION,
                        -> Unit // handled inside the sheet
                    }
                },
            )
        }

        // C-T23 / A-T09 full-screen in-app model supply (download / checksum / resume / extract).
        // Mounted last so it covers the onboarding guide or the grouped settings sheet; its own
        // controller is remembered by ModelSetupScreen and disposed on close.
        AnimatedVisibility(
            visible = modelSetupOpen,
            enter = modalEnter,
            exit = modalExit,
        ) {
            ModelSetupScreen(
                onClose = {
                    modelSetupOpen = false
                    controller.refreshOnDeviceModels()
                },
            )
        }
    }
}

@Composable
private fun OptionsControl(state: HoloVoiceUiState, controller: HoloVoiceController) {
    CaptionIconButton(R.string.caption_options, R.drawable.ic_hv_settings, state.optionsOpen) {
        controller.setOptionsOpen(!state.optionsOpen)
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
    val strongOutline = focused || highContrastControls()
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(HoloVoiceTokens.HitMin)
            .semantics { selected = active }
            .spatialGlass(shape, if (active) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurface, if (hovered) 6.dp else 3.dp)
            .then(if (strongOutline) Modifier.border(2.dp, HoloVoiceTokens.SelfSky, shape) else Modifier),
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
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
    isSelected: Boolean? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val outline = if (focused || highContrastControls()) {
        Modifier.border(2.dp, HoloVoiceTokens.SelfSky, RoundedCornerShape(HoloVoiceTokens.PillCorner))
    } else Modifier
    Button(onClick = onClick, size = ButtonDefaults.Regular,
        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin)
            .then(if (primary) Modifier else Modifier.spatialGlass(
                RoundedCornerShape(HoloVoiceTokens.PillCorner), HoloVoiceTokens.SlateGlassChip, if (hovered) 4.dp else 0.dp,
            )).then(outline).then(
            if (isSelected == null) Modifier else Modifier.semantics { selected = isSelected },
        ),
        interactionSource = interactions,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) HoloVoiceTokens.PrimaryCtaContainer else Color.Transparent,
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
internal fun captionFeedback(state: HoloVoiceUiState): String? =
    captionFeedback(state) { stringResource(it) }

internal inline fun captionFeedback(state: HoloVoiceUiState, localized: (Int) -> String): String? =
    state.statusBanner?.takeIf { it.isNotBlank() } ?: when (state.connectionStatus) {
        ConnectionStatus.ERROR -> localized(R.string.caption_retry_hint)
        ConnectionStatus.PERMISSION_REQUIRED -> localized(R.string.status_permission_needed)
        ConnectionStatus.ON_DEVICE_MODELS_MISSING -> localized(R.string.spatial_models_missing_hint)
        else -> null
    }

@Composable
internal fun captureSourceLabel(state: HoloVoiceUiState): String {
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
    var speakerManagerOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize().spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.Window)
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
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner),
                        HoloVoiceTokens.tierContainerColor(state.activeComputeTier))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = stringResource(HoloVoiceTokens.tierLabelRes(state.activeComputeTier)),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.tierAccentColor(state.activeComputeTier),
                )
            }
        }
        captionFeedback(state)?.let { message ->
            Text(message, style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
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
            onSaveExport = controller::saveExportPreview,
            onCloseExportPreview = controller::closeExportPreview,
            onEditCaption = controller::editCaptionText,
            onOpenSpeakerManagement = { speakerManagerOpen = true },
            isDetachedWindow = true,
        )
    }
        if (speakerManagerOpen) {
            SpeakerManagementSheet(
                state = state,
                onClose = { speakerManagerOpen = false },
                onRename = controller::renameSpeakerQuick,
                onSetColor = controller::setSpeakerColor,
                onMerge = controller::mergeSpeakers,
            )
        }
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
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        if (state.providerModal.open) {
            ProviderSettingsSheet(state, controller::updateProviderDraft, controller::selectDiscoveredDaemon,
                controller::applyProviderModal, controller::closeProviderModal)
            return@Column
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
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
                onOpenAppSettings = { LaunchActivity.openAppSettings() },
                isFullStage = true,
            )
        }
        if (state.headlineCaption != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                captionFeedback(state)?.let { message ->
                    Text(message, color = HoloVoiceTokens.TextPrimary, style = HoloVoiceTokens.MetadataLabel,
                        modifier = Modifier.weight(1f).padding(end = 12.dp)
                            .background(HoloVoiceTokens.GlassSurface, RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite })
                }
                CaptionButton(captureActionLabel(state), onCapture, primary = true)
            }
        }
    }
}
