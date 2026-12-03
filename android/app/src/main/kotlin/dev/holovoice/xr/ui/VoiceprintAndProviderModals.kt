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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.DiscoveredDaemon
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.TranslationBackend
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * Real >=2.5s VAD-Gated 192-dim CAM++ "Register My Voice" Onboarding Card:
 * - Zero synthetic sine waves — tracks real microphone voiced duration (`voicedDurationMs / targetVoicedDurationMs`)
 * - Fires a single purposeful haptic pulse when enrollment completes
 * - Single primary filled CTA, >= 60dp hit targets, >= 24dp separation before destructive Clear
 */
@Composable
fun VoiceprintOnboardingSheet(
    state: HoloVoiceUiState,
    onStartRecording: () -> Unit,
    onResetVoiceprint: () -> Unit,
    onClose: () -> Unit,
) {
    val modal = state.voiceprintModal
    val haptics = rememberHoloVoiceHaptics()

    LaunchedEffect(modal.stage) {
        if (modal.stage == VoiceprintStage.ENROLLED) {
            haptics.confirmAction()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(start = 28.dp, top = 20.dp, end = 28.dp, bottom = 56.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 520.dp, max = 680.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(HoloVoiceTokens.GlassModalSurface)
                .border(1.5.dp, HoloVoiceTokens.SelfSky.copy(alpha = 0.65f), RoundedCornerShape(HoloVoiceTokens.OuterCorner))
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
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.SlateGlassChip,
                        contentColor = HoloVoiceTokens.ChipTextLight,
                    ),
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

            // Live real microphone waveform strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                    .background(HoloVoiceTokens.SlateGlassChip)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val bars = if (modal.waveformSamples.isEmpty()) List(16) { 0.08f } else modal.waveformSamples.takeLast(16)
                bars.forEach { level ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((8 + (level * 34)).dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                when {
                                    modal.stage == VoiceprintStage.ENROLLED -> HoloVoiceTokens.LiveEmerald
                                    modal.vadActive -> HoloVoiceTokens.LiveEmerald
                                    else -> HoloVoiceTokens.SelfSky
                                },
                            ),
                    )
                }
            }

            val statusLine = when (modal.stage) {
                VoiceprintStage.IDLE -> stringResource(R.string.voiceprint_idle_hint)
                VoiceprintStage.RECORDING -> stringResource(
                    R.string.voiceprint_recording,
                    modal.voicedDurationMs.toInt(),
                    modal.targetVoicedDurationMs.toInt(),
                )
                VoiceprintStage.ENROLLED -> "${stringResource(R.string.voiceprint_done)} · ${(modal.enrolledConfidence * 100).toInt()}%"
            }
            Text(
                text = statusLine,
                style = HoloVoiceTokens.NameplateLabel,
                color = if (modal.stage == VoiceprintStage.ENROLLED) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.SelfSky,
            )

            modal.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.DangerRose,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                Button(
                    onClick = onStartRecording,
                    enabled = modal.stage != VoiceprintStage.RECORDING,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                        contentColor = HoloVoiceTokens.PrimaryCtaContent,
                    ),
                    leadingIcon = { SpatialGlyph(iconRes = R.drawable.ic_hv_voiceprint) },
                ) {
                    Text(
                        text = stringResource(
                            if (modal.stage == VoiceprintStage.ENROLLED) R.string.voiceprint_re_enroll
                            else R.string.voiceprint_start,
                        ),
                        style = HoloVoiceTokens.NameplateLabel,
                        maxLines = 1,
                    )
                }

                if (state.selfSpeaker.enrolled) {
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
 * Multi-Tier Compute, Real ASR Engine, AudioSource & GMS-Free Translation Settings Modal:
 * - Zero Demo option — exposes all 4 compute tiers & 6 real providers
 * - Live mDNS `_holovoice._tcp` auto-discovered Mac daemon chips
 * - Selectable AudioSourceMode (`UNPROCESSED` / `CAMCORDER` / `MIC`) preserving interlocutor voices
 * - GMS-free real-time translation backend selector + high-contrast dark-crystal inputs
 * - Cleanly clipped vertical-scroll body above a dedicated divider + bottom footer with Toolbar clearance
 */
@Composable
fun ProviderSettingsSheet(
    state: HoloVoiceUiState,
    onUpdateDraft: ((ProviderModalState) -> ProviderModalState) -> Unit,
    onSelectDiscoveredDaemon: (DiscoveredDaemon) -> Unit,
    onApply: () -> Unit,
    onClose: () -> Unit,
) {
    val modal = state.providerModal
    val readiness = state.providerReadiness
    val closeSettingsLabel = stringResource(R.string.provider_close_settings)
    val scrollState = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 56.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 700.dp, max = 900.dp)
                .heightIn(max = 590.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(HoloVoiceTokens.GlassModalSurface)
                .border(1.5.dp, HoloVoiceTokens.GlassBorderActive, RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            // Modal header with distinct Close Settings semantics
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
                    modifier = Modifier
                        .heightIn(min = HoloVoiceTokens.HitMin)
                        .semantics { contentDescription = closeSettingsLabel },
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.SlateGlassChip,
                        contentColor = HoloVoiceTokens.ChipTextLight,
                    ),
                ) {
                    Text(
                        text = closeSettingsLabel,
                        style = HoloVoiceTokens.MetadataLabel,
                        maxLines = 1,
                    )
                }
            }

            // Clipped scrollable settings body so lower sections never collide with the footer
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HoloVoiceTokens.ChipCorner))
                    .verticalScroll(scrollState)
                    .padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
            ) {
                // 6 real providers across 4 compute tiers (2-column ergonomic grid)
                Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
                    ProviderKind.entries.chunked(2).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                        ) {
                            rowItems.forEach { kind ->
                                val selected = modal.draftProvider == kind
                                val ready = when (kind) {
                                    ProviderKind.ON_DEVICE_SHERPA -> readiness.onDevice || state.onDeviceModelsReady
                                    ProviderKind.MAC_LAN_DAEMON -> readiness.local
                                    ProviderKind.PHONE_COMPANION -> state.phoneCompanionConnected || readiness.onDevice
                                    ProviderKind.OPENAI_REALTIME -> readiness.openai || modal.draftCloudApiKey.isNotBlank()
                                    ProviderKind.DOUBAO_REALTIME -> readiness.doubao || modal.draftCloudApiKey.isNotBlank()
                                    ProviderKind.DEEPGRAM_NOVA3 -> readiness.deepgram || modal.draftCloudApiKey.isNotBlank()
                                }
                                val tierLabel = stringResource(HoloVoiceTokens.tierLabelRes(kind.tier))
                                val statusBadge = stringResource(
                                    if (ready) R.string.provider_ready else R.string.provider_setup_needed,
                                )
                                Button(
                                    onClick = { onUpdateDraft { it.copy(draftProvider = kind, validationError = null) } },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = HoloVoiceTokens.HitMin),
                                    size = ButtonDefaults.Regular,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (selected) HoloVoiceTokens.tierContainerColor(kind.tier) else HoloVoiceTokens.SlateGlassChip,
                                        contentColor = if (selected) HoloVoiceTokens.tierAccentColor(kind.tier) else HoloVoiceTokens.ChipTextLight,
                                    ),
                                ) {
                                    Text(
                                        text = "$tierLabel · ${kind.displayName} ($statusBadge)",
                                        style = HoloVoiceTokens.MetadataLabel,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                // Selected provider hint
                Text(
                    text = "${modal.draftProvider.endpointHint} — ${modal.draftProvider.protocolNote}",
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 2,
                )

                // mDNS discovered Mac LAN daemons (1-tap select)
                if (state.discoveredDaemons.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        Text(
                            text = stringResource(R.string.provider_mdns_discovered),
                            style = HoloVoiceTokens.MetadataLabel,
                            color = HoloVoiceTokens.LiveEmerald,
                        )
                        state.discoveredDaemons.take(3).forEach { d ->
                            Button(
                                onClick = { onSelectDiscoveredDaemon(d) },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = HoloVoiceTokens.LiveEmeraldContainer,
                                    contentColor = HoloVoiceTokens.LiveEmerald,
                                ),
                            ) {
                                Text(text = "${d.name} (${d.host}:${d.port})", style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
                            }
                        }
                    }
                }

                // High-contrast Daemon URL & Pairing Token inputs
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.provider_daemon_url),
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                    ) {
                        HoloVoiceTextField(
                            value = modal.draftDaemonUrl,
                            onValueChange = { url -> onUpdateDraft { it.copy(draftDaemonUrl = url, validationError = null) } },
                            modifier = Modifier.weight(1.4f),
                            placeholderText = "http://127.0.0.1:9488",
                            singleLine = true,
                        )
                        HoloVoiceTextField(
                            value = modal.draftPairingToken,
                            onValueChange = { tok -> onUpdateDraft { it.copy(draftPairingToken = tok) } },
                            modifier = Modifier.weight(1f),
                            placeholderText = stringResource(R.string.provider_pairing_token),
                            singleLine = true,
                        )
                    }
                }

                // Microphone AudioSourceMode (avoids headset beamforming suppressing interlocutors)
                Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
                    Text(
                        text = stringResource(R.string.provider_audio_source),
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AudioSourceMode.entries.forEach { src ->
                            val active = modal.draftAudioSourceMode == src
                            Button(
                                onClick = { onUpdateDraft { it.copy(draftAudioSourceMode = src) } },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (active) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.SlateGlassChip,
                                    contentColor = if (active) HoloVoiceTokens.SelfSky else HoloVoiceTokens.ChipTextLight,
                                ),
                            ) {
                                Text(text = src.labelZh, style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Button(
                            onClick = { onUpdateDraft { it.copy(draftAutoRouteComputeTier = !it.draftAutoRouteComputeTier) } },
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (modal.draftAutoRouteComputeTier) HoloVoiceTokens.LiveEmeraldContainer else HoloVoiceTokens.SlateGlassChip,
                                contentColor = if (modal.draftAutoRouteComputeTier) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.ChipTextLight,
                            ),
                        ) {
                            Text(
                                text = "${stringResource(R.string.provider_auto_route)}: ${if (modal.draftAutoRouteComputeTier) "ON" else "OFF"}",
                                style = HoloVoiceTokens.MetadataLabel,
                                maxLines = 1,
                            )
                        }
                    }
                }

                // Target Language + GMS-Free Translation Backend + Endpoint
                Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.provider_translation_section),
                            style = HoloVoiceTokens.MetadataLabel,
                            color = HoloVoiceTokens.TextSecondary,
                        )
                        Text(
                            text = "· ${state.translatorStatusDetail}",
                            style = HoloVoiceTokens.MetadataLabel,
                            color = if (state.translatorReachable) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.TextMetadata,
                            maxLines = 1,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf("zh" to "ZH", "en" to "EN", "ja" to "JA", "ko" to "KO").forEach { (code, label) ->
                            val active = modal.draftTargetLang == code
                            Button(
                                onClick = { onUpdateDraft { it.copy(draftTargetLang = code) } },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (active) HoloVoiceTokens.SpeakerVioletContainer else HoloVoiceTokens.SlateGlassChip,
                                    contentColor = if (active) HoloVoiceTokens.SpeakerViolet else HoloVoiceTokens.ChipTextLight,
                                ),
                            ) {
                                Text(text = label, style = HoloVoiceTokens.MetadataLabel)
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        Button(
                            onClick = { onUpdateDraft { it.copy(draftStereoSplit = !it.draftStereoSplit) } },
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (modal.draftStereoSplit) HoloVoiceTokens.LiveEmeraldContainer else HoloVoiceTokens.SlateGlassChip,
                                contentColor = if (modal.draftStereoSplit) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.ChipTextLight,
                            ),
                        ) {
                            Text(
                                text = "${stringResource(R.string.provider_stereo_split)}: ${if (modal.draftStereoSplit) "ON" else "OFF"}",
                                style = HoloVoiceTokens.MetadataLabel,
                                maxLines = 1,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(
                            TranslationBackend.AUTO,
                            TranslationBackend.LOCAL_LLM,
                            TranslationBackend.OPENAI,
                            TranslationBackend.DOUBAO,
                            TranslationBackend.OFF,
                        ).forEach { backend ->
                            val active = modal.draftTranslationBackend == backend
                            Button(
                                onClick = { onUpdateDraft { it.copy(draftTranslationBackend = backend) } },
                                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                                size = ButtonDefaults.Small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (active) HoloVoiceTokens.SelfSkyContainer else HoloVoiceTokens.SlateGlassChip,
                                    contentColor = if (active) HoloVoiceTokens.SelfSky else HoloVoiceTokens.ChipTextLight,
                                ),
                            ) {
                                Text(text = backend.labelEn.take(10), style = HoloVoiceTokens.MetadataLabel, maxLines = 1)
                            }
                        }
                    }

                    HoloVoiceTextField(
                        value = modal.draftTranslationEndpoint,
                        onValueChange = { ep -> onUpdateDraft { it.copy(draftTranslationEndpoint = ep) } },
                        modifier = Modifier.fillMaxWidth(),
                        placeholderText = stringResource(R.string.provider_translation_endpoint),
                        singleLine = true,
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

            // Subtle divider separating scrollable form content from the dedicated bottom footer
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(HoloVoiceTokens.GlassBorder),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onApply,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                        contentColor = HoloVoiceTokens.PrimaryCtaContent,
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

/**
 * Zero-Install Phone Companion Mic QR Pairing Modal:
 * Renders a scannable ISO QR code pointing to `/companion?code=...` (or direct Space Pro WS `:9490`)
 * so scanning with an iPhone turns it into an interlocutor table microphone in 3 seconds.
 */
@Composable
fun PhoneCompanionQrSheet(
    state: HoloVoiceUiState,
    onRefreshUrl: () -> Unit,
    onSwitchToCompanionTier: () -> Unit,
    onClose: () -> Unit,
) {
    val qrTarget = state.phoneCompanionPairingUrl?.takeIf { it.isNotBlank() }
        ?: state.phoneCompanionEndpoint?.takeIf { it.isNotBlank() }
        ?: "${state.providerConfig.daemonUrl.trimEnd('/')}/companion"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(start = 28.dp, top = 20.dp, end = 28.dp, bottom = 56.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 580.dp, max = 740.dp)
                .clip(RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .background(HoloVoiceTokens.GlassModalSurface)
                .border(1.5.dp, HoloVoiceTokens.AttentionAmber.copy(alpha = 0.65f), RoundedCornerShape(HoloVoiceTokens.OuterCorner))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.companion_title),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                )
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = onClose,
                    modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HoloVoiceTokens.SlateGlassChip,
                        contentColor = HoloVoiceTokens.ChipTextLight,
                    ),
                ) {
                    Text(text = stringResource(R.string.provider_cancel), style = HoloVoiceTokens.MetadataLabel)
                }
            }

            Text(
                text = stringResource(R.string.companion_subtitle),
                style = HoloVoiceTokens.TranslationBody,
                color = HoloVoiceTokens.TextSecondary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                ScannableQrCodeCard(content = qrTarget, qrSize = 200.dp)

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
                ) {
                    Text(
                        text = if (state.phoneCompanionConnected) {
                            stringResource(R.string.companion_connected, state.phoneCompanionEndpoint ?: "LAN")
                        } else {
                            stringResource(R.string.companion_waiting)
                        },
                        style = HoloVoiceTokens.NameplateLabel,
                        color = if (state.phoneCompanionConnected) HoloVoiceTokens.LiveEmerald else HoloVoiceTokens.AttentionAmber,
                    )

                    Text(
                        text = "${stringResource(R.string.companion_web_url)}\n$qrTarget",
                        style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary,
                    )

                    state.phoneCompanionEndpoint?.let { ws ->
                        Text(
                            text = "${stringResource(R.string.companion_ws_direct)}\n$ws",
                            style = HoloVoiceTokens.MetadataLabel,
                            color = HoloVoiceTokens.TextMetadata,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
                        Button(
                            onClick = onSwitchToCompanionTier,
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Regular,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HoloVoiceTokens.PrimaryCtaContainer,
                                contentColor = HoloVoiceTokens.PrimaryCtaContent,
                            ),
                        ) {
                            Text(text = stringResource(R.string.tier_phone_companion), style = HoloVoiceTokens.NameplateLabel)
                        }
                        Button(
                            onClick = onRefreshUrl,
                            modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin),
                            size = ButtonDefaults.Regular,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HoloVoiceTokens.SlateGlassChip,
                                contentColor = HoloVoiceTokens.ChipTextLight,
                            ),
                        ) {
                            Text(text = "QR", style = HoloVoiceTokens.MetadataLabel)
                        }
                    }
                }
            }
        }
    }
}
