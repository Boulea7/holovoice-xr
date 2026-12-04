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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.R
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.DiscoveredDaemon
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.ProviderModalState
import dev.holovoice.xr.model.TranslationBackend
import dev.holovoice.xr.model.VoiceprintStage
import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.state.HoloVoiceUiState
import dev.holovoice.xr.translate.ClausePrefixTranslator
import okhttp3.HttpUrl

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
                .spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.GlassModalSurface, 5.dp)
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
                val bars = modal.waveformSamples.takeLast(16)
                repeat(16) { index ->
                    val level = bars.getOrNull(index)?.coerceIn(0f, 1f) ?: 0f
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((level * 42).dp)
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
    val destinations = remember(modal.open) { ProviderDestinationsDraft() }
    val invalidEndpoint = stringResource(R.string.provider_custom_endpoint_required)
    val closeSettingsLabel = stringResource(R.string.provider_close_settings)
    val scrollState = rememberScrollState()
    var advanced by rememberSaveable { mutableStateOf(false) }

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
                .spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.GlassModalSurface, 5.dp)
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
                SettingsLabel(R.string.provider_speech_source)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ComputeTier.entries.forEach { tier ->
                        SettingsChoice(stringResource(HoloVoiceTokens.tierLabelRes(tier)), modal.draftProvider.tier == tier) {
                            if (modal.draftProvider.tier != tier) {
                                val provider = ProviderKind.entries.first { it.tier == tier }
                                onUpdateDraft { destinations.withSpeechProvider(it, provider) }
                            }
                        }
                    }
                }
                if (modal.draftProvider == ProviderKind.ON_DEVICE_SHERPA) {
                    val label = when {
                        state.providerReadiness.onDevice -> R.string.status_on_device_ready
                        state.loadingModels -> R.string.caption_loading_models
                        !state.modelStatus.ready -> R.string.spatial_models_missing_title
                        else -> R.string.caption_model_failed
                    }
                    Text(stringResource(label), style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextMetadata)
                }
                if (modal.draftProvider.tier == ComputeTier.CLOUD_REALTIME) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProviderKind.entries.filter { it.tier == ComputeTier.CLOUD_REALTIME }.forEach { kind ->
                            SettingsChoice(kind.displayName, modal.draftProvider == kind) {
                                if (kind != modal.draftProvider) {
                                    onUpdateDraft { destinations.withSpeechProvider(it, kind) }
                                }
                            }
                        }
                    }
                }
                if (modal.draftProvider == ProviderKind.MAC_LAN_DAEMON) {
                    state.discoveredDaemons.take(3).forEach { daemon ->
                        SettingsChoice(daemon.name, daemon.url == modal.draftDaemonUrl) { onSelectDiscoveredDaemon(daemon) }
                    }
                }
                SettingsLabel(R.string.provider_translation_section)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsChoice(stringResource(R.string.caption_original), !modal.draftBilingual) {
                        onUpdateDraft { it.copy(draftBilingual = false) }
                    }
                    listOf("zh" to "中文", "en" to "English", "ja" to "日本語", "ko" to "한국어").forEach { (code, label) ->
                        SettingsChoice(label, modal.draftBilingual && modal.draftTargetLang == code) {
                            onUpdateDraft { it.copy(draftTargetLang = code, draftBilingual = true,
                                draftTranslationBackend = if (it.draftTranslationBackend == TranslationBackend.OFF)
                                    TranslationBackend.AUTO else it.draftTranslationBackend) }
                        }
                    }
                }
                if (modal.draftBilingual) {
                    Text(state.translatorStatusDetail, style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextSecondary)
                }

                SettingsChoice(stringResource(if (advanced) R.string.provider_hide_details else R.string.provider_advanced),
                    advanced) { advanced = !advanced }
                if (advanced) {
                    if (modal.draftProvider.tier != ComputeTier.ON_DEVICE_OFFLINE) {
                        SettingsLabel(R.string.provider_daemon_url)
                        HoloVoiceTextField(modal.draftDaemonUrl, { url -> onUpdateDraft { destinations.withDaemonAddress(it, url) } },
                            Modifier.fillMaxWidth(), placeholderText = "http://127.0.0.1:9488")
                        HoloVoiceTextField(modal.draftPairingToken, { token -> onUpdateDraft { it.copy(draftPairingToken = token) } },
                            Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_pairing_token), secret = true)
                        if (modal.draftPairingToken.isBlank()) {
                            HoloVoiceTextField(modal.draftPairingCode, { code -> onUpdateDraft { it.copy(draftPairingCode = code) } },
                                Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_pairing_code), secret = true)
                        }
                    }
                    if (modal.draftProvider.tier == ComputeTier.CLOUD_REALTIME) {
                        SettingsLabel(R.string.provider_cloud_key)
                        HoloVoiceTextField(modal.draftCloudApiKey, { key -> onUpdateDraft { it.copy(draftCloudApiKey = key) } },
                            Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_cloud_key), secret = true)
                        if (modal.draftProvider == ProviderKind.DOUBAO_REALTIME) {
                            HoloVoiceTextField(modal.draftCloudAppKey, { key -> onUpdateDraft { it.copy(draftCloudAppKey = key) } },
                                Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_cloud_app_key), secret = true)
                        }
                    }
                    if (modal.draftProvider != ProviderKind.PHONE_COMPANION) {
                        SettingsLabel(R.string.provider_audio_source)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AudioSourceMode.entries.forEach { mode ->
                                SettingsChoice(if (RuntimeStrings.isChinese()) mode.labelZh else mode.labelEn,
                                    modal.draftAudioSourceMode == mode) {
                                    onUpdateDraft { it.copy(draftAudioSourceMode = mode) }
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsChoice(toggleLabel(R.string.provider_stereo_split, modal.draftStereoSplit), modal.draftStereoSplit) {
                                onUpdateDraft { it.copy(draftStereoSplit = !it.draftStereoSplit) }
                            }
                            if (modal.draftProvider.tier != ComputeTier.ON_DEVICE_OFFLINE) {
                                SettingsChoice(toggleLabel(R.string.provider_auto_route, modal.draftAutoRouteComputeTier), modal.draftAutoRouteComputeTier) {
                                    onUpdateDraft { it.copy(draftAutoRouteComputeTier = !it.draftAutoRouteComputeTier) }
                                }
                            }
                        }
                    }
                    if (modal.draftBilingual) {
                        SettingsLabel(R.string.provider_translation_service)
                        TranslationBackend.entries.filter { it != TranslationBackend.OFF }.chunked(3).forEach { group ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                group.forEach { backend ->
                                    SettingsChoice(if (RuntimeStrings.isChinese()) backend.labelZh else backend.labelEn,
                                        modal.draftTranslationBackend == backend) {
                                        if (backend != modal.draftTranslationBackend) {
                                            onUpdateDraft { destinations.withTranslationBackend(it, backend) }
                                        }
                                    }
                                }
                            }
                        }
                        HoloVoiceTextField(modal.draftTranslationEndpoint, { url -> onUpdateDraft { destinations.withTranslationAddress(it, url) } },
                            Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_translation_endpoint))
                        HoloVoiceTextField(modal.draftTranslationModel, { name -> onUpdateDraft { it.copy(draftTranslationModel = name) } },
                            Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_translation_model))
                        HoloVoiceTextField(modal.draftTranslationApiKey, { key -> onUpdateDraft { destinations.withTranslationKey(it, key) } },
                            Modifier.fillMaxWidth(), placeholderText = stringResource(R.string.provider_translation_key), secret = true)
                    }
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
                    .background(HoloVoiceTokens.Separator),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        if (modal.draftBilingual && modal.draftTranslationBackend == TranslationBackend.CUSTOM &&
                            !ClausePrefixTranslator.validEndpoint(modal.draftTranslationEndpoint)
                        ) {
                            onUpdateDraft { it.copy(validationError = invalidEndpoint) }
                        } else {
                            onApply()
                        }
                    },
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

// Bound to one settings sheet. Temporary edits can return to the original address
// without either losing its credentials or exposing them to another origin.
internal class ProviderDestinationsDraft {
    private val pairing = mutableMapOf<HttpUrl, Pair<String, String>>()
    private val speechKeys = mutableMapOf<ProviderKind, Pair<String, String>>()
    private val translationKeys = mutableMapOf<Pair<TranslationBackend, HttpUrl>, String>()
    private val translationDestinations = mutableMapOf<TranslationBackend, Pair<String, String>>()

    fun withSpeechProvider(draft: ProviderModalState, provider: ProviderKind): ProviderModalState {
        if (draft.draftProvider.tier == ComputeTier.CLOUD_REALTIME) {
            speechKeys[draft.draftProvider] = draft.draftCloudApiKey to draft.draftCloudAppKey
        }
        val keys = speechKeys[provider]
        return draft.copy(draftProvider = provider, draftCloudApiKey = keys?.first.orEmpty(),
            draftCloudAppKey = keys?.second.orEmpty(), validationError = null)
    }

    fun withDaemonAddress(draft: ProviderModalState, url: String): ProviderModalState {
        HoloVoiceDaemonClient.credentialOrigin(draft.draftDaemonUrl)?.let {
            pairing[it] = draft.draftPairingToken to draft.draftPairingCode
        }
        val credentials = HoloVoiceDaemonClient.credentialOrigin(url)?.let(pairing::get)
        return draft.copy(draftDaemonUrl = url, draftPairingToken = credentials?.first.orEmpty(),
            draftPairingCode = credentials?.second.orEmpty(), validationError = null)
    }

    fun withTranslationAddress(draft: ProviderModalState, url: String): ProviderModalState =
        changeTranslation(draft, draft.draftTranslationBackend, url, draft.draftTranslationModel)

    fun withTranslationBackend(draft: ProviderModalState, backend: TranslationBackend): ProviderModalState {
        translationDestinations[draft.draftTranslationBackend] = draft.draftTranslationEndpoint to draft.draftTranslationModel
        val (endpoint, model) = translationDestinations[backend] ?: when (backend) {
            TranslationBackend.AUTO, TranslationBackend.LOCAL_LLM -> ClausePrefixTranslator.DEFAULT_LOCAL_LLM_URL to ClausePrefixTranslator.DEFAULT_LOCAL_MODEL
            TranslationBackend.OPENAI -> ClausePrefixTranslator.DEFAULT_OPENAI_CHAT_URL to ClausePrefixTranslator.DEFAULT_OPENAI_MODEL
            TranslationBackend.DOUBAO -> ClausePrefixTranslator.DEFAULT_DOUBAO_ARK_URL to ClausePrefixTranslator.DEFAULT_DOUBAO_MODEL
            TranslationBackend.DEEPL -> ClausePrefixTranslator.DEFAULT_DEEPL_PRO_URL to "deepl"
            TranslationBackend.CUSTOM -> draft.draftTranslationEndpoint to draft.draftTranslationModel
            TranslationBackend.OFF -> "" to ""
        }
        return changeTranslation(draft, backend, endpoint, model)
    }

    fun withTranslationKey(draft: ProviderModalState, key: String): ProviderModalState {
        // DeepL Free keys use a separate official host. Respect manually configured proxies.
        val knownDeepL = draft.draftTranslationEndpoint == ClausePrefixTranslator.DEFAULT_DEEPL_PRO_URL ||
            draft.draftTranslationEndpoint == ClausePrefixTranslator.DEFAULT_DEEPL_FREE_URL
        val endpoint = if (draft.draftTranslationBackend == TranslationBackend.DEEPL && knownDeepL) {
            if (key.trim().endsWith(":fx")) ClausePrefixTranslator.DEFAULT_DEEPL_FREE_URL else ClausePrefixTranslator.DEFAULT_DEEPL_PRO_URL
        } else draft.draftTranslationEndpoint
        return draft.copy(draftTranslationEndpoint = endpoint, draftTranslationApiKey = key)
    }

    private fun changeTranslation(draft: ProviderModalState, backend: TranslationBackend, url: String, model: String): ProviderModalState {
        HoloVoiceDaemonClient.credentialOrigin(draft.draftTranslationEndpoint)?.let {
            translationKeys[draft.draftTranslationBackend to it] = draft.draftTranslationApiKey
        }
        val key = HoloVoiceDaemonClient.credentialOrigin(url)?.let { translationKeys[backend to it] }
        return draft.copy(draftTranslationBackend = backend, draftTranslationEndpoint = url,
            draftTranslationModel = model, draftTranslationApiKey = key.orEmpty(), validationError = null)
    }
}

@Composable
private fun SettingsLabel(label: Int) {
    Text(stringResource(label), style = HoloVoiceTokens.NameplateLabel, color = HoloVoiceTokens.TextPrimary)
}

@Composable
private fun toggleLabel(label: Int, enabled: Boolean): String = stringResource(
    R.string.provider_toggle_status, stringResource(label),
    stringResource(if (enabled) R.string.provider_enabled else R.string.provider_disabled),
)

@Composable
private fun SettingsChoice(label: String, active: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin).semantics { selected = active },
        size = ButtonDefaults.Small, colors = ButtonDefaults.buttonColors(
            containerColor = if (active) HoloVoiceTokens.PrimaryCtaContainer else HoloVoiceTokens.SlateGlassChip,
            contentColor = if (active) HoloVoiceTokens.PrimaryCtaContent else HoloVoiceTokens.ChipTextLight,
        )) { Text(label, style = HoloVoiceTokens.NameplateLabel, maxLines = 2) }
}

@Composable
fun PhoneCompanionQrSheet(
    state: HoloVoiceUiState,
    onRefreshUrl: () -> Unit,
    onSwitchToCompanionTier: () -> Unit,
    onOpenPairingCode: () -> Unit,
    onClose: () -> Unit,
) {
    val qrTarget = state.phoneCompanionPairingUrl
    val qrStatus = state.pairingQr
    Box(modifier = Modifier.fillMaxSize().background(HoloVoiceTokens.GlassGalgameArc).padding(24.dp),
        contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.widthIn(max = 640.dp).spatialGlass(RoundedCornerShape(24.dp), HoloVoiceTokens.GlassModalSurface, 5.dp)
            .verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.companion_title), modifier = Modifier.weight(1f),
                    style = HoloVoiceTokens.TitleSpatial, color = HoloVoiceTokens.TextPrimary)
                CaptionButton(R.string.provider_cancel, onClose)
            }
            // T13: explicit same-network requirement + reachability classification so the QR
            // never pretends a loopback/unreachable address is scannable.
            PairingQrStatusCard(hint = qrStatus.hint, baseUrl = qrStatus.baseUrl)
            if (qrTarget != null) {
                ScannableQrCodeCard(content = qrTarget, qrSize = 180.dp)
                Text(stringResource(R.string.companion_web_hint),
                    style = HoloVoiceTokens.TranslationBody, color = HoloVoiceTokens.TextSecondary)
                Text(stringResource(R.string.companion_qr_same_wifi),
                    style = HoloVoiceTokens.MetadataLabel, color = HoloVoiceTokens.TextMetadata)
            } else {
                Text(stringResource(R.string.companion_no_web),
                    style = HoloVoiceTokens.TranslationBody, color = HoloVoiceTokens.TextSecondary)
            }
            HoloVoiceDaemonClient.phoneReceiverAddress(state.phoneCompanionEndpoint)?.let { address ->
                Text(stringResource(R.string.companion_native_endpoint, address), style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata)
                if (!state.sessionRequested || state.activeComputeTier != ComputeTier.PHONE_COMPANION) {
                    Text(stringResource(R.string.companion_receiver_start_hint), style = HoloVoiceTokens.MetadataLabel,
                        color = HoloVoiceTokens.TextSecondary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CaptionButton(R.string.companion_use, onSwitchToCompanionTier, primary = true)
                CaptionButton(R.string.caption_recheck, onRefreshUrl)
                CaptionButton(R.string.companion_enter_code, onOpenPairingCode)
            }
        }
    }
}

/**
 * T13 — colored reachability/same-network status line for the pairing QR sheet. The mapping from
 * the pure [dev.holovoice.xr.state.PairingQrHint] to localized copy and token color is the only
 * UI concern here; selection/classification logic is unit-tested in PairingQrPlanTest.
 */
@Composable
private fun PairingQrStatusCard(
    hint: dev.holovoice.xr.state.PairingQrHint,
    baseUrl: String?,
) {
    val (messageRes, accent) = when (hint) {
        dev.holovoice.xr.state.PairingQrHint.QR_READY_LAN_SAME_SUBNET ->
            R.string.companion_qr_ready_same to HoloVoiceTokens.LiveEmerald
        dev.holovoice.xr.state.PairingQrHint.QR_READY_HTTPS ->
            R.string.companion_qr_https to HoloVoiceTokens.LiveEmerald
        dev.holovoice.xr.state.PairingQrHint.QR_READY_LAN_UNVERIFIED ->
            R.string.companion_qr_ready_unverified to HoloVoiceTokens.AttentionAmber
        dev.holovoice.xr.state.PairingQrHint.CODE_UNAVAILABLE ->
            R.string.companion_qr_code_failed to HoloVoiceTokens.AttentionAmber
        dev.holovoice.xr.state.PairingQrHint.NO_LAN_BASE ->
            R.string.companion_qr_no_lan to HoloVoiceTokens.AttentionAmber
    }
    Column(
        modifier = Modifier.fillMaxWidth()
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.ChipCorner), HoloVoiceTokens.GlassSurface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(messageRes),
            style = HoloVoiceTokens.NameplateLabel,
            color = accent,
        )
        if (!baseUrl.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.companion_qr_address, baseUrl),
                style = HoloVoiceTokens.MetadataLabel,
                color = HoloVoiceTokens.TextMetadata,
            )
        }
    }
}
