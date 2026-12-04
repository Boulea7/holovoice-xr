package dev.holovoice.xr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.state.HoloVoiceUiState
import dev.holovoice.xr.state.OnboardingStep

/**
 * T09 — first-launch three-step guide overlay (mic -> optional camera/face anchoring -> ready).
 *
 * The step/permission rules live in [dev.holovoice.xr.state.OnboardingGuideMachine] (unit
 * tested); this composable only renders the current state and routes actions to the controller
 * / platform permission entry points. The microphone denial state renders a prominent recovery
 * card with retry and the system app-settings shortcut.
 */
@Composable
fun OnboardingGuideOverlay(
    state: HoloVoiceUiState,
    onRequestMicrophone: () -> Unit,
    onRequestCamera: () -> Unit,
    onSkipCamera: () -> Unit,
    onNext: () -> Unit,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRefreshModels: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModelSetup: () -> Unit,
) {
    val guide = state.onboarding
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 560.dp, max = 720.dp)
                .spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.GlassModalSurface, 5.dp)
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StepProgress(stepOrdinal = guide.step.ordinal)
                Text(
                    text = stringResource(R.string.onboarding_step_indicator, guide.stepNumber),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                )
                Spacer(modifier = Modifier.weight(1f))
                CaptionIconButton(
                    label = R.string.provider_cancel,
                    glyph = R.drawable.ic_hv_close,
                    active = false,
                    onClick = onDismiss,
                )
            }

            val (titleRes, bodyRes, glyphRes) = when (guide.step) {
                OnboardingStep.MICROPHONE -> Triple(
                    R.string.onboarding_mic_title,
                    R.string.onboarding_mic_body,
                    R.drawable.ic_hv_mic,
                )
                OnboardingStep.CAMERA -> Triple(
                    R.string.onboarding_camera_title,
                    R.string.onboarding_camera_body,
                    R.drawable.ic_hv_camera,
                )
                OnboardingStep.READY -> Triple(
                    R.string.onboarding_ready_title,
                    R.string.onboarding_ready_body,
                    R.drawable.ic_hv_spatial,
                )
            }

            Box(
                modifier = Modifier
                    .size(72.dp)
                    .spatialGlass(RoundedCornerShape(HoloVoiceTokens.InnerCorner), HoloVoiceTokens.SelfSkyContainer, 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                SpatialGlyph(iconRes = glyphRes, tint = HoloVoiceTokens.SelfSky, glyphSize = 36.dp)
            }

            Text(
                text = stringResource(titleRes),
                style = HoloVoiceTokens.TitleSpatial.copy(fontSize = 28.sp, lineHeight = 36.sp),
                color = HoloVoiceTokens.TextPrimary,
            )
            Text(
                text = stringResource(bodyRes),
                style = HoloVoiceTokens.TranslationBody,
                color = HoloVoiceTokens.TextSecondary,
            )

            when (guide.step) {
                OnboardingStep.MICROPHONE -> MicrophoneStepContent(
                    granted = guide.micGranted,
                    showRecovery = guide.showMicRecovery,
                    onRequestMicrophone = onRequestMicrophone,
                    onOpenAppSettings = onOpenAppSettings,
                    onNext = onNext,
                )

                OnboardingStep.CAMERA -> CameraStepContent(
                    granted = guide.cameraGranted,
                    onRequestCamera = onRequestCamera,
                    onSkip = onSkipCamera,
                    onNext = onNext,
                )

                OnboardingStep.READY -> ReadyStepContent(
                    state = state,
                    onStart = onStart,
                    onExplore = onDismiss,
                    onRefreshModels = onRefreshModels,
                    onOpenProviders = onOpenProviders,
                    onOpenModelSetup = onOpenModelSetup,
                )
            }
        }
    }
}

@Composable
private fun StepProgress(stepOrdinal: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(OnboardingStep.entries.size) { index ->
            val reached = index <= stepOrdinal
            Box(
                modifier = Modifier
                    .size(if (index == stepOrdinal) 12.dp else 9.dp)
                    .clip(CircleShape)
                    .background(if (reached) HoloVoiceTokens.SelfSky else HoloVoiceTokens.SlateGlassChip),
            )
        }
    }
}

@Composable
private fun MicrophoneStepContent(
    granted: Boolean,
    showRecovery: Boolean,
    onRequestMicrophone: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onNext: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
        if (granted) {
            StatusChip(text = stringResource(R.string.perm_mic_granted), container = HoloVoiceTokens.LiveEmeraldContainer,
                color = HoloVoiceTokens.LiveEmerald)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CaptionButton(R.string.onboarding_next, onNext, primary = true)
            }
        } else {
            if (showRecovery) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                        .background(HoloVoiceTokens.DangerRoseContainer)
                        .padding(16.dp),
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
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CaptionButton(R.string.perm_grant_mic, onRequestMicrophone, primary = true, icon = R.drawable.ic_hv_mic)
                if (showRecovery) {
                    CaptionButton(R.string.perm_system_settings, onOpenAppSettings)
                }
            }
        }
    }
}

@Composable
private fun CameraStepContent(
    granted: Boolean,
    onRequestCamera: () -> Unit,
    onSkip: () -> Unit,
    onNext: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
        Text(
            text = stringResource(R.string.perm_camera_optional_hint),
            style = HoloVoiceTokens.MetadataLabel,
            color = HoloVoiceTokens.TextMetadata,
        )
        if (granted) {
            StatusChip(text = stringResource(R.string.perm_camera_granted), container = HoloVoiceTokens.LiveEmeraldContainer,
                color = HoloVoiceTokens.LiveEmerald)
            CaptionButton(R.string.onboarding_next, onNext, primary = true)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CaptionButton(R.string.perm_grant_camera, onRequestCamera, primary = true, icon = R.drawable.ic_hv_camera)
                CaptionButton(R.string.onboarding_skip_camera, onSkip)
            }
        }
    }
}

@Composable
private fun ReadyStepContent(
    state: HoloVoiceUiState,
    onStart: () -> Unit,
    onExplore: () -> Unit,
    onRefreshModels: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModelSetup: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
        val offlineMissingModels = state.activeComputeTier == ComputeTier.ON_DEVICE_OFFLINE &&
            !state.modelStatus.ready
        if (state.loadingModels) {
            StatusChip(text = stringResource(R.string.caption_loading_models),
                container = HoloVoiceTokens.SelfSkyContainer, color = HoloVoiceTokens.SelfSky)
        } else if (offlineMissingModels) {
            // Contract A-T09 / C-T23: the in-app ModelSetupScreen downloads, verifies and
            // extracts the five offline artifacts on the headset; re-check and the provider
            // path remain available for the adb-script / other-source fallbacks.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                    .background(HoloVoiceTokens.AttentionAmberContainer)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.spatial_models_missing_hint),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CaptionButton(
                        label = R.string.model_setup_download,
                        onClick = onOpenModelSetup,
                        primary = true,
                        icon = R.drawable.ic_hv_spatial,
                    )
                    CaptionButton(R.string.caption_recheck, onRefreshModels)
                    CaptionButton(R.string.action_providers, onOpenProviders)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            CaptionButton(R.string.caption_start, onStart, primary = true, icon = R.drawable.ic_hv_mic)
            CaptionButton(R.string.onboarding_explore, onExplore)
        }
    }
}

@Composable
private fun StatusChip(text: String, container: Color, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(HoloVoiceTokens.PillCorner))
            .background(container)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(text = text, style = HoloVoiceTokens.MetadataLabel, color = color, maxLines = 1)
    }
}
