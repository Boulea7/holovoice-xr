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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import dev.holovoice.xr.R
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * 3-Second "Register My Voice" Onboarding Card (CE-011 open -> enroll -> feedback -> close):
 * - Single primary filled CTA (`Start 3s Enrollment`)
 * - >= 60dp hit targets, >= 16dp standard spacing, >= 24dp separation before destructive Reset
 */
@Composable
fun VoiceprintOnboardingSheet(
    state: HoloVoiceUiState,
    onStartRecording: () -> Unit,
    onResetVoiceprint: () -> Unit,
    onClose: () -> Unit,
) {
    val modal = state.voiceprintModal

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 520.dp, max = 660.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(HoloVoiceTokens.GlassSurfaceElevated)
                .border(1.5.dp, HoloVoiceTokens.SelfSky.copy(alpha = 0.6f), RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.voiceprint_title),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                )
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = onClose,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                ) {
                    Text(text = stringResource(R.string.provider_cancel), style = HoloVoiceTokens.MetadataLabel)
                }
            }

            Text(
                text = stringResource(R.string.voiceprint_subtitle),
                style = HoloVoiceTokens.TranslationBody,
                color = HoloVoiceTokens.TextSecondary,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HoloVoiceTokens.InnerCorner))
                    .background(HoloVoiceTokens.SelfSkyContainer)
                    .padding(18.dp),
            ) {
                Text(
                    text = stringResource(R.string.voiceprint_prompt),
                    style = HoloVoiceTokens.CaptionFinal,
                    color = HoloVoiceTokens.TextPrimary,
                )
            }

            // Live 3-second acoustic progress & waveform strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                    .background(HoloVoiceTokens.GlassSurfaceSubtle)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val bars = if (modal.waveformSamples.isEmpty()) List(16) { 0.15f } else modal.waveformSamples.takeLast(16)
                bars.forEach { level ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((10 + (level * 30)).dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (modal.stage == VoiceprintStage.ENROLLED) HoloVoiceTokens.LiveEmerald
                                else HoloVoiceTokens.SelfSky,
                            ),
                    )
                }
            }

            val statusLine = when (modal.stage) {
                VoiceprintStage.IDLE -> "Ready for 3-second calibration (AudioRecord or offline loopback)."
                VoiceprintStage.RECORDING -> stringResource(R.string.voiceprint_recording, modal.elapsedMs.toInt())
                VoiceprintStage.ENROLLED -> "${stringResource(R.string.voiceprint_done)} · ${(modal.enrolledConfidence * 100).toInt()}% confidence"
            }
            Text(
                text = statusLine,
                style = HoloVoiceTokens.NameplateLabel,
                color = if (modal.stage == VoiceprintStage.ENROLLED) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.SelfSky,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                // Single primary CTA (CE-010)
                Button(
                    onClick = onStartRecording,
                    enabled = modal.stage != VoiceprintStage.RECORDING,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PicoTheme.colorScheme.fillPrimary,
                        contentColor = PicoTheme.colorScheme.labelPrimaryLight,
                    ),
                    leadingIcon = {
                        SpatialGlyph(iconRes = R.drawable.ic_hv_voiceprint)
                    },
                ) {
                    Text(
                        text = if (modal.stage == VoiceprintStage.ENROLLED) "Re-Enroll (3s)" else stringResource(R.string.voiceprint_start),
                        style = HoloVoiceTokens.NameplateLabel,
                        maxLines = 1,
                    )
                }

                if (state.selfSpeaker.enrolled) {
                    // Destructive action strictly separated by >= 24dp (HoloVoiceTokens.DestructiveGap)
                    Spacer(modifier = Modifier.width(HoloVoiceTokens.DestructiveGap))
                    Button(
                        onClick = onResetVoiceprint,
                        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HoloVoiceTokens.DangerRoseContainer,
                            contentColor = HoloVoiceTokens.DangerRose,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.voiceprint_reset),
                            style = HoloVoiceTokens.MetadataLabel,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Provider Selector & Audio Pipeline Modal (CE-011):
 * - Demo Simulator / OpenAI GPT Realtime / Doubao Real-Time / Local sherpa-onnx
 * - Zero hardcoded API keys — reads daemon URL & optional local pairing token securely from user input
 */
@Composable
fun ProviderSettingsSheet(
    state: HoloVoiceUiState,
    onUpdateDraft: ((ProviderModalState) -> ProviderModalState) -> Unit,
    onApply: () -> Unit,
    onClose: () -> Unit,
) {
    val modal = state.providerModal
    val readiness = state.providerReadiness

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 660.dp, max = 820.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(HoloVoiceTokens.GlassSurfaceElevated)
                .border(1.5.dp, HoloVoiceTokens.GlassBorderActive, RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.provider_title),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                )
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = onClose,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                ) {
                    Text(text = stringResource(R.string.provider_cancel), style = HoloVoiceTokens.MetadataLabel)
                }
            }

            // Provider selector grid (2x2 >= 60dp tiles, >= 16dp spacing)
            Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
                val rows = ProviderKind.entries.chunked(2)
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        rowItems.forEach { kind ->
                            val selected = modal.draftProvider == kind
                            val ready = when (kind) {
                                ProviderKind.DEMO -> readiness.demo
                                ProviderKind.OPENAI_REALTIME -> readiness.openai
                                ProviderKind.DOUBAO_REALTIME -> readiness.doubao
                                ProviderKind.LOCAL_SHERPA_ONNX -> readiness.local
                            }
                            val badge = if (kind == ProviderKind.DEMO || ready) "Ready" else "Env Key Needed"
                            Button(
                                onClick = { onUpdateDraft { it.copy(draftProvider = kind, validationError = null) } },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Regular,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (selected) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.GlassSurfaceSubtle,
                                    contentColor = if (selected) HoloVoiceTokens.SelfSky else HoloVoiceTokens.TextPrimary,
                                ),
                            ) {
                                Text(
                                    text = "${kind.displayName} · $badge",
                                    style = HoloVoiceTokens.MetadataLabel,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            // Selected provider verified protocol hint
            Text(
                text = "${modal.draftProvider.endpointHint} — ${modal.draftProvider.protocolNote}",
                style = HoloVoiceTokens.MetadataLabel,
                color = HoloVoiceTokens.TextMetadata,
                maxLines = 2,
            )

            // Daemon URL (no autoFocus!)
            Text(
                text = stringResource(R.string.provider_daemon_url),
                style = HoloVoiceTokens.MetadataLabel,
                color = HoloVoiceTokens.TextSecondary,
            )
            TextField(
                value = modal.draftDaemonUrl,
                onValueChange = { url -> onUpdateDraft { it.copy(draftDaemonUrl = url, validationError = null) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = HoloVoiceTokens.HitMin),
                singleLine = true,
            )

            // Language + Dual-TX USB Stereo Split toggles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf("zh" to "Target ZH", "en" to "Target EN", "ja" to "Target JA").forEach { (code, label) ->
                    val active = modal.draftTargetLang == code
                    Button(
                        onClick = { onUpdateDraft { it.copy(draftTargetLang = code) } },
                        modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (active) HoloVoiceTokens.DemoVioletContainer else HoloVoiceTokens.GlassSurfaceSubtle,
                            contentColor = if (active) HoloVoiceTokens.DemoViolet else HoloVoiceTokens.TextSecondary,
                        ),
                    ) {
                        Text(text = label, style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Button(
                    onClick = { onUpdateDraft { it.copy(draftStereoSplit = !it.draftStereoSplit) } },
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (modal.draftStereoSplit) HoloVoiceTokens.LiveEmeraldContainer else HoloVoiceTokens.GlassSurfaceSubtle,
                        contentColor = if (modal.draftStereoSplit) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.TextSecondary,
                    ),
                ) {
                    Text(
                        text = "${stringResource(R.string.provider_stereo_split)}: ${if (modal.draftStereoSplit) "On" else "Off"}",
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }

            modal.validationError?.let { err ->
                Text(
                    text = err,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.DangerRose,
                )
            }

            // Single primary filled CTA (CE-010)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(
                    onClick = onApply,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PicoTheme.colorScheme.fillPrimary,
                        contentColor = PicoTheme.colorScheme.labelPrimaryLight,
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.provider_connect),
                        style = HoloVoiceTokens.NameplateLabel,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
