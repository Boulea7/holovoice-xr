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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.LocalContentColor
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.TabBar
import com.pico.spatial.ui.design.windows.Toolbar
import com.pico.spatial.ui.design.windows.ToolbarDefaults
import com.pico.spatial.ui.platform.ViewPoint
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

/**
 * Primary Cloud Crystal Spatial HUD (`holovoice_main_window`):
 * - Collapsed leading vertical rail (`TabBar`) with strictly 3 flagship modes (Spatial MR / Dialogue / Transcript)
 * - Single compact bottom pill ornament (`Toolbar`) with >= 60dp hit targets and >= 16dp gaps
 * - Single page-owned header with live Compute Tier Pill (`离线端侧` / `Mac算力` / `手机伴侣` / `云端实时`),
 *   Phone Companion QR launcher, Detached Transcript Window launcher, and Full MR Stage launcher
 */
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
    val detectedFaceCount by spatial.detectedFaceCount.collectAsState()

    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val followPoints = remember(isRtl) {
        setOf(ViewPoint.Front, if (isRtl) ViewPoint.Right else ViewPoint.Left)
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 24.dp, top = 20.dp, end = 24.dp, bottom = 52.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            SinglePageHeader(
                state = state,
                onDismissBanner = controller::dismissBanner,
                onOpenProviders = controller::openProviderModal,
                onOpenPhoneCompanion = { spatial.openCompanionModal(controller) },
                onOpenPopoutTranscript = { HoloVoiceOsHooks.openDetachedTranscriptWindow(context) },
                onOpenFullStage = { uiScope.launch { HoloVoiceOsHooks.openFullMrStage(context) } },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                AnimatedContent(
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
                            detectedFaceCount = detectedFaceCount,
                            onSelectAnchoringMode = { spatial.setAnchoringMode(it, controller) },
                            onPinSpeaker = { spatial.pinSpeakerAtPreferredRay(it, controller) },
                            onUnpinSpeaker = controller::unpinSpeaker,
                            onAssignRadialSeat = { speakerId, preset ->
                                spatial.assignRadialSeat(speakerId, preset, controller)
                            },
                            onRenameSpeakerQuick = controller::renameSpeakerQuick,
                            onFocusSpeaker = controller::focusSpeaker,
                            onRequestMicPermission = { LaunchActivity.requestMicrophonePermission() },
                            onRequestCameraPermission = { LaunchActivity.requestCameraPermission() },
                            onOpenProviders = controller::openProviderModal,
                            onRefreshModels = { controller.refreshOnDeviceModels(autoStartAfterLoad = true) },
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
        }

        // Collapsed leading vertical rail (strictly 3 primary display modes)
        TabBar(followViewpoints = followPoints) {
            item(
                selected = state.displayMode == DisplayMode.SPATIAL_MR,
                onClick = { controller.switchMode(DisplayMode.SPATIAL_MR) },
                mainContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_hv_spatial),
                        contentDescription = stringResource(R.string.mode_spatial_mr),
                        tint = LocalContentColor.current,
                    )
                },
                supportContent = { Text(text = stringResource(R.string.mode_spatial_mr)) },
            )
            item(
                selected = state.displayMode == DisplayMode.GALGAME_VN,
                onClick = { controller.switchMode(DisplayMode.GALGAME_VN) },
                mainContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_hv_galgame),
                        contentDescription = stringResource(R.string.mode_galgame_vn),
                        tint = LocalContentColor.current,
                    )
                },
                supportContent = { Text(text = stringResource(R.string.mode_galgame_vn)) },
            )
            item(
                selected = state.displayMode == DisplayMode.FEISHU_CALM,
                onClick = { controller.switchMode(DisplayMode.FEISHU_CALM) },
                mainContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_hv_transcript),
                        contentDescription = stringResource(R.string.mode_feishu_calm),
                        tint = LocalContentColor.current,
                    )
                },
                supportContent = { Text(text = stringResource(R.string.mode_feishu_calm)) },
            )
        }

        // Single compact bottom pill ornament with >= 60dp ergonomic hit targets and >= 16dp spacing
        HoloVoiceBottomPillOrnament(
            state = state,
            followPoints = followPoints,
            onToggleMic = {
                if (!state.micPermissionGranted) {
                    LaunchActivity.requestMicrophonePermission()
                } else {
                    controller.toggleMicStreaming()
                }
            },
            onToggleBilingual = controller::toggleBilingual,
            onOpenVoiceprint = controller::openVoiceprintModal,
            onOpenProviders = controller::openProviderModal,
        )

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
private fun SinglePageHeader(
    state: HoloVoiceUiState,
    onDismissBanner: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenPhoneCompanion: () -> Unit,
    onOpenPopoutTranscript: () -> Unit,
    onOpenFullStage: () -> Unit,
) {
    val titleRes = when (state.displayMode) {
        DisplayMode.SPATIAL_MR -> R.string.spatial_mr_title
        DisplayMode.GALGAME_VN -> R.string.galgame_title
        DisplayMode.FEISHU_CALM -> R.string.feishu_title
    }
    val statusColor = when (state.connectionStatus) {
        ConnectionStatus.CONNECTED, ConnectionStatus.ON_DEVICE_READY -> HoloVoiceTokens.LiveEmerald
        ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING, ConnectionStatus.ON_DEVICE_MODELS_MISSING ->
            HoloVoiceTokens.AttentionAmber
        ConnectionStatus.PERMISSION_REQUIRED, ConnectionStatus.ERROR -> HoloVoiceTokens.DangerRose
        ConnectionStatus.IDLE -> HoloVoiceTokens.SelfSky
    }
    val statusLabel = when (state.connectionStatus) {
        ConnectionStatus.ON_DEVICE_READY -> stringResource(R.string.status_on_device_ready)
        ConnectionStatus.ON_DEVICE_MODELS_MISSING -> stringResource(R.string.status_models_missing)
        ConnectionStatus.PERMISSION_REQUIRED -> stringResource(R.string.status_permission_needed)
        ConnectionStatus.CONNECTING -> stringResource(R.string.status_connecting)
        ConnectionStatus.CONNECTED -> stringResource(R.string.status_connected, state.providerConfig.provider.displayName)
        ConnectionStatus.RECONNECTING -> stringResource(R.string.status_reconnecting)
        ConnectionStatus.ERROR -> stringResource(R.string.status_error)
        ConnectionStatus.IDLE -> stringResource(R.string.status_idle)
    }

    val tierAccent = HoloVoiceTokens.tierAccentColor(state.activeComputeTier)
    val tierContainer = HoloVoiceTokens.tierContainerColor(state.activeComputeTier)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .background(HoloVoiceTokens.GlassSurface)
            .border(1.dp, HoloVoiceTokens.GlassBorder, RoundedCornerShape(HoloVoiceTokens.InnerCorner))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(titleRes),
                style = HoloVoiceTokens.TitleSpatial,
                color = HoloVoiceTokens.TextPrimary,
                maxLines = 1,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = state.statusBanner ?: statusLabel,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 1,
                )
            }
        }

        AnimatedVisibility(
            visible = state.statusBanner != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
        ) {
            IconButton(
                onClick = onDismissBanner,
                modifier = Modifier.defaultMinSize(
                    minWidth = HoloVoiceTokens.HitMin,
                    minHeight = HoloVoiceTokens.HitMin,
                ),
            ) {
                SpatialGlyph(
                    iconRes = R.drawable.ic_hv_close,
                    contentDescription = stringResource(R.string.provider_cancel),
                    tint = HoloVoiceTokens.TextSecondary,
                )
            }
        }

        // Compute Tier Pill (`离线端侧` / `Mac算力` / `手机伴侣` / `云端实时`)
        Button(
            onClick = onOpenProviders,
            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
            size = ButtonDefaults.Regular,
            colors = ButtonDefaults.buttonColors(
                containerColor = tierContainer,
                contentColor = tierAccent,
            ),
        ) {
            Text(
                text = stringResource(HoloVoiceTokens.tierLabelRes(state.activeComputeTier)),
                style = HoloVoiceTokens.NameplateLabel,
                maxLines = 1,
            )
        }

        // Phone Companion QR launcher
        Button(
            onClick = onOpenPhoneCompanion,
            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
            size = ButtonDefaults.Regular,
            colors = ButtonDefaults.buttonColors(
                containerColor = HoloVoiceTokens.GlassSurfaceElevated,
                contentColor = HoloVoiceTokens.TextPrimary,
            ),
            leadingIcon = {
                SpatialGlyph(iconRes = R.drawable.ic_hv_mic, glyphSize = HoloVoiceTokens.GlyphSmall)
            },
        ) {
            Text(
                text = stringResource(R.string.action_phone_companion),
                style = HoloVoiceTokens.MetadataLabel,
                maxLines = 1,
            )
        }

        // Detached Multi-Window Transcript Launcher
        Button(
            onClick = onOpenPopoutTranscript,
            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
            size = ButtonDefaults.Regular,
            colors = ButtonDefaults.buttonColors(
                containerColor = HoloVoiceTokens.GlassSurfaceElevated,
                contentColor = HoloVoiceTokens.TextPrimary,
            ),
            leadingIcon = {
                SpatialGlyph(iconRes = R.drawable.ic_hv_popout)
            },
        ) {
            Text(
                text = stringResource(R.string.action_popout_transcript),
                style = HoloVoiceTokens.MetadataLabel,
                maxLines = 1,
            )
        }

        // Full Space MR Stage Launcher
        Button(
            onClick = onOpenFullStage,
            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
            size = ButtonDefaults.Regular,
            colors = ButtonDefaults.buttonColors(
                containerColor = HoloVoiceTokens.GlassSurfaceElevated,
                contentColor = HoloVoiceTokens.TextPrimary,
            ),
            leadingIcon = {
                SpatialGlyph(iconRes = R.drawable.ic_hv_spatial)
            },
        ) {
            Text(
                text = stringResource(R.string.action_full_stage),
                style = HoloVoiceTokens.MetadataLabel,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HoloVoiceBottomPillOrnament(
    state: HoloVoiceUiState,
    followPoints: Set<ViewPoint>,
    onToggleMic: () -> Unit,
    onToggleBilingual: () -> Unit,
    onOpenVoiceprint: () -> Unit,
    onOpenProviders: () -> Unit,
) {
    Toolbar(
        followViewpoints = followPoints,
        contentConfiguration = ToolbarDefaults.contentConfiguration(),
        supportingConfiguration = ToolbarDefaults.supportingConfiguration(),
        content = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onToggleMic,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.micStreaming) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurfaceElevated,
                        contentColor = if (state.micStreaming) HoloVoiceTokens.SelfSky else HoloVoiceTokens.TextPrimary,
                    ),
                    leadingIcon = {
                        SpatialGlyph(iconRes = if (state.micStreaming) R.drawable.ic_hv_mic else R.drawable.ic_hv_mic_off)
                    },
                ) {
                    Text(
                        text = stringResource(if (state.micStreaming) R.string.action_mic_live else R.string.action_mic_muted),
                        style = HoloVoiceTokens.NameplateLabel,
                        maxLines = 1,
                    )
                }

                Button(
                    onClick = onToggleBilingual,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.providerConfig.bilingualEnabled) HoloVoiceTokens.LiveEmeraldContainer else HoloVoiceTokens.GlassSurfaceElevated,
                        contentColor = if (state.providerConfig.bilingualEnabled) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.TextPrimary,
                    ),
                    leadingIcon = {
                        SpatialGlyph(iconRes = R.drawable.ic_hv_translate)
                    },
                ) {
                    Text(
                        text = stringResource(
                            if (state.providerConfig.bilingualEnabled) R.string.action_bilingual_on
                            else R.string.action_bilingual_off,
                        ),
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }
        },
        supportingContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onOpenVoiceprint,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.GlassSurfaceElevated,
                        contentColor = HoloVoiceTokens.TextPrimary,
                    ),
                    leadingIcon = {
                        SpatialGlyph(iconRes = R.drawable.ic_hv_voiceprint)
                    },
                ) {
                    Text(
                        text = if (state.selfSpeaker.enrolled) {
                            "${stringResource(R.string.action_register_voice)} ✓"
                        } else {
                            stringResource(R.string.action_register_voice)
                        },
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }

                Button(
                    onClick = onOpenProviders,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.GlassSurfaceElevated,
                        contentColor = HoloVoiceTokens.TextPrimary,
                    ),
                    leadingIcon = {
                        SpatialGlyph(iconRes = R.drawable.ic_hv_settings)
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_providers),
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }
        },
    )
}

/**
 * Detachable secondary PICO OS 6 `WindowContainer` (`holovoice_transcript_window`):
 * Searchable speaker timeline, live voiceprint roster, and Feishu-Minutes-style SRT/VTT/Markdown export.
 */
@Composable
fun DetachedTranscriptWindow(
    controller: HoloVoiceController,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    Column(
        modifier = modifier
            .fillMaxSize()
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
    val detectedFaceCount by spatial.detectedFaceCount.collectAsState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(28.dp),
    ) {
        SpatialMrCaptionsView(
            state = state,
            anchoringMode = anchoringMode,
            faceSensorState = cameraFaceState,
            detectedFaceCount = detectedFaceCount,
            onSelectAnchoringMode = { spatial.setAnchoringMode(it, controller) },
            onPinSpeaker = { spatial.pinSpeakerAtPreferredRay(it, controller) },
            onUnpinSpeaker = controller::unpinSpeaker,
            onAssignRadialSeat = { speakerId, preset ->
                spatial.assignRadialSeat(speakerId, preset, controller)
            },
            onRenameSpeakerQuick = controller::renameSpeakerQuick,
            onFocusSpeaker = controller::focusSpeaker,
            onRequestMicPermission = { LaunchActivity.requestMicrophonePermission() },
            onRequestCameraPermission = { LaunchActivity.requestCameraPermission() },
            onOpenProviders = controller::openProviderModal,
            onRefreshModels = { controller.refreshOnDeviceModels(autoStartAfterLoad = true) },
            isFullStage = true,
        )
    }
}
