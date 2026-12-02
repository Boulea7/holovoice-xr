package dev.holovoice.xr.ui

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
import kotlinx.coroutines.launch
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
import dev.holovoice.xr.model.ConnectionStatus
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.state.HoloVoiceController
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * Primary Cloud Crystal Spatial HUD (`holovoice_main_window`):
 * - Collapsed leading vertical rail (`TabBar`) with strictly 3 flagship modes (Spatial MR / Galgame / Transcript)
 * - Single compact bottom pill ornament (`Toolbar`) with >= 60dp hit targets and >= 16dp gaps
 * - Single page-owned header (zero dual headers, CE-004 / CE-012)
 */
@Composable
fun HoloVoiceMainWindow(
    controller: HoloVoiceController,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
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
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            SinglePageHeader(
                state = state,
                onDismissBanner = controller::dismissBanner,
                onOpenPopoutTranscript = { HoloVoiceOsHooks.openDetachedTranscriptWindow(context) },
                onOpenFullStage = { uiScope.launch { HoloVoiceOsHooks.openFullMrStage(context) } },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (state.displayMode) {
                    DisplayMode.SPATIAL_MR -> SpatialMrCaptionsView(
                        state = state,
                        onTogglePin = controller::togglePinSpeaker,
                        onFocusSpeaker = controller::focusSpeaker,
                        onPanYaw = controller::panViewerYaw,
                        onResetYaw = controller::resetViewerYaw,
                        onToggleFaceAssist = controller::toggleFaceBoxAssist,
                    )

                    DisplayMode.GALGAME_VN -> GalgameNovelModeView(
                        state = state,
                        onSelectQuickReply = controller::selectQuickReply,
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
            onToggleMic = controller::toggleMicStreaming,
            onToggleBilingual = controller::toggleBilingual,
            onOpenVoiceprint = controller::openVoiceprintModal,
            onOpenProviders = controller::openProviderModal,
        )

        // CE-011 Full-lifecycle modals
        if (state.voiceprintModal.open) {
            VoiceprintOnboardingSheet(
                state = state,
                onStartRecording = controller::startVoiceprintEnrollment,
                onResetVoiceprint = controller::resetVoiceprint,
                onClose = controller::closeVoiceprintModal,
            )
        }

        if (state.providerModal.open) {
            ProviderSettingsSheet(
                state = state,
                onUpdateDraft = controller::updateProviderDraft,
                onApply = controller::applyProviderModal,
                onClose = controller::closeProviderModal,
            )
        }
    }
}

@Composable
private fun SinglePageHeader(
    state: HoloVoiceUiState,
    onDismissBanner: () -> Unit,
    onOpenPopoutTranscript: () -> Unit,
    onOpenFullStage: () -> Unit,
) {
    val titleRes = when (state.displayMode) {
        DisplayMode.SPATIAL_MR -> R.string.spatial_mr_title
        DisplayMode.GALGAME_VN -> R.string.galgame_title
        DisplayMode.FEISHU_CALM -> R.string.feishu_title
    }
    val statusColor = when (state.connectionStatus) {
        ConnectionStatus.CONNECTED -> HoloVoiceTokens.LiveEmerald
        ConnectionStatus.DEMO_LOCAL -> HoloVoiceTokens.DemoViolet
        ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> HoloVoiceTokens.AttentionAmber
        ConnectionStatus.ERROR -> HoloVoiceTokens.DangerRose
    }
    val statusLabel = when (state.connectionStatus) {
        ConnectionStatus.CONNECTED -> "Live · ${state.providerConfig.provider.displayName}"
        ConnectionStatus.DEMO_LOCAL -> "Demo Simulator · Zero-Key"
        ConnectionStatus.CONNECTING -> "Connecting…"
        ConnectionStatus.RECONNECTING -> "Fallback Demo · Reconnecting"
        ConnectionStatus.ERROR -> "Offline"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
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

        if (state.statusBanner != null) {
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

        Button(
            onClick = onOpenPopoutTranscript,
            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
            size = ButtonDefaults.Regular,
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

        Button(
            onClick = onOpenFullStage,
            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
            size = ButtonDefaults.Regular,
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
                // Single primary filled CTA inside bottom ornament (CE-010)
                Button(
                    onClick = onToggleMic,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.micStreaming) HoloVoiceTokens.SelfSkyContainer else PicoTheme.colorScheme.fillTertiary,
                        contentColor = if (state.micStreaming) HoloVoiceTokens.SelfSky else HoloVoiceTokens.TextSecondary,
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
 * Secondary independent PICO OS 6 `WindowContainer` (`holovoice_transcript_window`)
 * allowing users to pin the searchable Feishu Calm transcript beside their live workspace.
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
        Text(
            text = "${stringResource(R.string.app_name)} · ${stringResource(R.string.mode_feishu_calm)}",
            style = HoloVoiceTokens.TitleSpatial,
            color = HoloVoiceTokens.TextPrimary,
        )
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
        )
    }
}

/**
 * Passthrough-first Full Space `Stage` (`holovoice_mr_stage`) rendering spatial per-speaker
 * Cloud Crystal caption pills anchored directly in physical room space with WorldAnchor pinning.
 */
@Composable
fun FullMrStageContent(
    controller: HoloVoiceController,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(28.dp),
    ) {
        SpatialMrCaptionsView(
            state = state,
            onTogglePin = controller::togglePinSpeaker,
            onFocusSpeaker = controller::focusSpeaker,
            onPanYaw = controller::panViewerYaw,
            onResetYaw = controller::resetViewerYaw,
            onToggleFaceAssist = controller::toggleFaceBoxAssist,
            isFullStage = true,
        )
    }
}
