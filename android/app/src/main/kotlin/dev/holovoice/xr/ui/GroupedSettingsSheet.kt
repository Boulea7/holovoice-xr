package dev.holovoice.xr.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * T10 — grouped settings page replacing the old horizontal gear popover:
 * six groups (source/backend, captions/translation, voiceprint, phone companion,
 * windows/full stage, permissions/privacy), real Switch controls with selected state,
 * >= 60dp hit targets and gaze/focus hover rings. The privacy group opens an in-sheet
 * data-practices summary; the canonical hosted policy arrives with T07 (contract A-T10).
 * T11 adds the caption appearance/accessibility panel (font, density, contrast, spacing,
 * reduce motion, color-blind palette) with persisted settings.
 */
@Composable
fun GroupedSettingsSheet(
    state: HoloVoiceUiState,
    onClose: () -> Unit,
    onAction: (SettingsAction) -> Unit,
    onToggleBilingual: () -> Unit,
    onAppearanceChange: (CaptionAppearanceSettings) -> Unit,
    onRecognitionLanguageChange: (String) -> Unit = {},
    onSaveHotwords: (List<String>) -> Unit = {},
    onOpenPrivacyPolicy: () -> Unit = {},
) {
    var page by remember { mutableStateOf(SettingsPageState()) }
    var privacyOpen by remember { mutableStateOf(false) }
    var appearanceOpen by remember { mutableStateOf(false) }
    var recognitionOpen by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloVoiceTokens.GlassGalgameArc)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 620.dp, max = 880.dp)
                .spatialGlass(RoundedCornerShape(HoloVoiceTokens.OuterCorner), HoloVoiceTokens.GlassModalSurface, 5.dp)
                .padding(28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (page.openSection != null || privacyOpen || appearanceOpen || recognitionOpen) {
                    CaptionIconButton(
                        label = R.string.settings_back,
                        glyph = R.drawable.ic_hv_chevron_left,
                        active = false,
                        onClick = {
                            when {
                                recognitionOpen -> recognitionOpen = false
                                appearanceOpen -> appearanceOpen = false
                                privacyOpen -> privacyOpen = false
                                else -> page = page.backToGroups()
                            }
                        },
                    )
                }
                Text(
                    text = stringResource(
                        when {
                            recognitionOpen -> R.string.settings_recognition
                            appearanceOpen -> R.string.settings_appearance
                            privacyOpen -> R.string.settings_privacy_title
                            page.openSection != null -> page.openSection!!.titleRes
                            else -> R.string.settings_title
                        },
                    ),
                    style = HoloVoiceTokens.TitleSpatial,
                    color = HoloVoiceTokens.TextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                CaptionIconButton(
                    label = R.string.provider_cancel,
                    glyph = R.drawable.ic_hv_close,
                    active = false,
                    onClick = onClose,
                )
            }

            when {
                recognitionOpen -> RecognitionPanel(
                    state = state,
                    onLanguageChange = onRecognitionLanguageChange,
                    onSaveHotwords = onSaveHotwords,
                )
                appearanceOpen -> AppearancePanel(
                    settings = state.appearance,
                    onChange = onAppearanceChange,
                )
                privacyOpen -> PrivacySummaryContent(
                    onBack = { privacyOpen = false },
                    onOpenFullPolicy = onOpenPrivacyPolicy,
                )
                page.openSection == null -> GroupList(onOpenGroup = { section -> page = page.open(section) })
                else -> SectionRows(
                    section = page.openSection!!,
                    state = state,
                    onRowClick = { row ->
                        when (row.action) {
                            SettingsAction.OPEN_PRIVACY_SUMMARY -> privacyOpen = true
                            SettingsAction.OPEN_APPEARANCE -> appearanceOpen = true
                            SettingsAction.OPEN_RECOGNITION -> recognitionOpen = true
                            SettingsAction.TOGGLE_BILINGUAL -> onToggleBilingual()
                            else -> onAction(row.action)
                        }
                    },
                    onToggleBilingual = onToggleBilingual,
                )
            }
        }
    }
}

/**
 * T17 recognition panel: explicit ASR language chips (Auto / zh / en / ja / ko / yue, matching
 * partition C's `AsrLanguage` wire ids) plus a hotword/terminology editor. Saving normalizes the
 * vocabulary through the same bounds as the engine (`AsrRecognitionSettings.normalizedHotwords`)
 * and the controller pushes it to the T24 engine and persists it.
 */
@Composable
private fun RecognitionPanel(
    state: HoloVoiceUiState,
    onLanguageChange: (String) -> Unit,
    onSaveHotwords: (List<String>) -> Unit,
) {
    var hotwordDraft by remember(state.recognition.hotwords) {
        mutableStateOf(state.recognition.hotwords.joinToString("\n"))
    }
    val parsedTerms = remember(hotwordDraft) { parseHotwordDraft(hotwordDraft) }
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
        Text(
            text = stringResource(R.string.recognition_language),
            style = HoloVoiceTokens.NameplateLabel,
            color = HoloVoiceTokens.TextPrimary,
        )
        FlowLanguageChips(
            selectedWire = state.recognition.languageWire,
            onSelect = onLanguageChange,
        )
        Text(
            text = stringResource(R.string.recognition_hotwords),
            style = HoloVoiceTokens.NameplateLabel,
            color = HoloVoiceTokens.TextPrimary,
        )
        HoloVoiceTextField(
            value = hotwordDraft,
            onValueChange = { hotwordDraft = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
            placeholderText = stringResource(R.string.recognition_hotwords_placeholder),
            singleLine = false,
        )
        Text(
            text = stringResource(R.string.recognition_hotwords_hint),
            style = HoloVoiceTokens.MetadataLabel,
            color = HoloVoiceTokens.TextMetadata,
        )
        Text(
            text = stringResource(R.string.recognition_hotwords_count, parsedTerms.size.coerceAtMost(200)),
            style = HoloVoiceTokens.MetadataLabel,
            color = HoloVoiceTokens.SelfSky,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CaptionButton(
                label = R.string.recognition_save,
                onClick = { onSaveHotwords(parsedTerms) },
                primary = true,
            )
        }
    }
}

/** Parses the free-text hotword draft: newlines or commas separate terms; blanks dropped. */
internal fun parseHotwordDraft(draft: String): List<String> =
    draft.split('\n', ',', '，', ';', '；')
        .map { it.trim().replace(Regex("\\s+"), " ") }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(200)

@Composable
private fun FlowLanguageChips(
    selectedWire: String,
    onSelect: (String) -> Unit,
) {
    val choices = listOf(
        "auto" to R.string.recognition_auto,
        "zh" to R.string.language_zh,
        "en" to R.string.language_en,
        "ja" to R.string.language_ja,
        "ko" to R.string.language_ko,
        "yue" to R.string.language_yue,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { (wire, labelRes) ->
            val active = selectedWire.equals(wire, ignoreCase = true)
            Button(
                onClick = { onSelect(wire) },
                modifier = Modifier.heightIn(min = HoloVoiceTokens.HitMin)
                    .semantics { selected = active },
                size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (active) HoloVoiceTokens.PrimaryCtaContainer else HoloVoiceTokens.SlateGlassChip,
                    contentColor = if (active) HoloVoiceTokens.PrimaryCtaContent else HoloVoiceTokens.ChipTextLight,
                ),
            ) {
                Text(stringResource(labelRes), style = HoloVoiceTokens.NameplateLabel, maxLines = 1)
            }
        }
    }
}

/**
 * T11 appearance & accessibility panel: font size, background density, line spacing sliders
 * plus high-contrast / reduce-motion / color-blind-palette switches and a reset. Every change
 * is persisted by the controller via CaptionAppearanceStore.
 */
@Composable
private fun AppearancePanel(
    settings: CaptionAppearanceSettings,
    onChange: (CaptionAppearanceSettings) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
        AppearanceSliderRow(
            labelRes = R.string.settings_font_size,
            value = settings.fontScale,
            range = CaptionAppearanceSettings.FONT_SCALE_MIN..CaptionAppearanceSettings.FONT_SCALE_MAX,
            display = "${(settings.fontScale * 100).toInt()}%",
            onValueChange = { onChange(settings.copy(fontScale = it)) },
        )
        AppearanceSliderRow(
            labelRes = R.string.settings_background_density,
            value = settings.backgroundOpacity,
            range = CaptionAppearanceSettings.BG_OPACITY_MIN..CaptionAppearanceSettings.BG_OPACITY_MAX,
            display = "${(settings.backgroundOpacity * 100).toInt()}%",
            onValueChange = { onChange(settings.copy(backgroundOpacity = it)) },
        )
        AppearanceSliderRow(
            labelRes = R.string.settings_line_spacing,
            value = settings.lineSpacingScale,
            range = CaptionAppearanceSettings.LINE_SPACING_MIN..CaptionAppearanceSettings.LINE_SPACING_MAX,
            display = "${(settings.lineSpacingScale * 100).toInt()}%",
            onValueChange = { onChange(settings.copy(lineSpacingScale = it)) },
        )
        AppearanceSwitchRow(
            labelRes = R.string.settings_high_contrast,
            checked = settings.highContrast,
            onToggle = { onChange(settings.copy(highContrast = !settings.highContrast)) },
        )
        AppearanceSwitchRow(
            labelRes = R.string.settings_reduce_motion,
            checked = settings.reduceMotion,
            onToggle = { onChange(settings.copy(reduceMotion = !settings.reduceMotion)) },
        )
        AppearanceSwitchRow(
            labelRes = R.string.settings_color_blind,
            checked = settings.colorBlindPalette,
            onToggle = { onChange(settings.copy(colorBlindPalette = !settings.colorBlindPalette)) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CaptionButton(R.string.settings_appearance_reset, { onChange(CaptionAppearanceSettings()) })
        }
    }
}

@Composable
private fun AppearanceSliderRow(
    @androidx.annotation.StringRes labelRes: Int,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onValueChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.ChipCorner), HoloVoiceTokens.GlassSurface)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(labelRes),
                style = HoloVoiceTokens.NameplateLabel,
                color = HoloVoiceTokens.TextPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            Text(
                text = display,
                style = HoloVoiceTokens.MetadataLabel,
                color = HoloVoiceTokens.SelfSky,
                maxLines = 1,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = HoloVoiceTokens.HitMin),
            valueRange = range,
        )
    }
}

@Composable
private fun AppearanceSwitchRow(
    @androidx.annotation.StringRes labelRes: Int,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val rim = if (focused || hovered || highContrastControls()) {
        Modifier.border(2.dp, HoloVoiceTokens.SelfSky, RoundedCornerShape(HoloVoiceTokens.PillCorner))
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = HoloVoiceTokens.HitMin)
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner), HoloVoiceTokens.GlassSurface)
            .then(rim)
            .clickable(interactionSource = interactions, indication = null, onClick = onToggle)
            .semantics { selected = checked }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            style = HoloVoiceTokens.NameplateLabel,
            color = HoloVoiceTokens.TextPrimary,
            modifier = Modifier.weight(1f),
        )
        HoloSwitch(checked = checked)
    }
}

@Composable
private fun GroupList(onOpenGroup: (SettingsSection) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsCatalog.groups().forEach { section ->
            SettingsRowShell(
                onClick = { onOpenGroup(section) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(HoloVoiceTokens.SelfSkyContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        SpatialGlyph(iconRes = section.iconRes, tint = HoloVoiceTokens.SelfSky, glyphSize = 22.dp)
                    }
                    Text(
                        text = stringResource(section.titleRes),
                        style = HoloVoiceTokens.NameplateLabel,
                        color = HoloVoiceTokens.TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    SpatialGlyph(
                        iconRes = R.drawable.ic_hv_chevron_right,
                        tint = HoloVoiceTokens.TextMetadata,
                        glyphSize = HoloVoiceTokens.GlyphSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionRows(
    section: SettingsSection,
    state: HoloVoiceUiState,
    onRowClick: (SettingsRow.ActionRow) -> Unit,
    onToggleBilingual: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsCatalog.rowsFor(section, state).forEach { row ->
            when (row) {
                is SettingsRow.ToggleRow -> ToggleSettingsRow(
                    row = row,
                    onToggle = onToggleBilingual,
                )

                is SettingsRow.ActionRow -> SettingsRowShell(
                    onClick = { onRowClick(row) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        row.iconRes?.let { icon ->
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HoloVoiceTokens.GlassSurfaceSubtle),
                                contentAlignment = Alignment.Center,
                            ) {
                                SpatialGlyph(iconRes = icon, tint = HoloVoiceTokens.SelfSky, glyphSize = 20.dp)
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(row.titleRes),
                                style = HoloVoiceTokens.NameplateLabel,
                                color = HoloVoiceTokens.TextPrimary,
                                maxLines = 1,
                            )
                            row.subtitleRes?.let { subtitle ->
                                Text(
                                    text = stringResource(subtitle),
                                    style = HoloVoiceTokens.MetadataLabel,
                                    color = HoloVoiceTokens.TextMetadata,
                                    maxLines = 2,
                                )
                            }
                        }
                        SpatialGlyph(
                            iconRes = R.drawable.ic_hv_chevron_right,
                            tint = HoloVoiceTokens.TextMetadata,
                            glyphSize = HoloVoiceTokens.GlyphSmall,
                        )
                    }
                }
            }
        }
    }
}

/**
 * A full-row Switch control: the whole row is clickable and exposes the selected state via
 * semantics (the same `selected` pattern used by the mode rail and speaker chips); [HoloSwitch]
 * is the animated visual track. The pinned PICO Compose set does not ship Modifier.toggleable.
 */
@Composable
private fun ToggleSettingsRow(
    row: SettingsRow.ToggleRow,
    onToggle: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val rim = if (focused || hovered || highContrastControls()) {
        Modifier.border(2.dp, HoloVoiceTokens.SelfSky, RoundedCornerShape(HoloVoiceTokens.PillCorner))
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = HoloVoiceTokens.HitMin)
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner), HoloVoiceTokens.GlassSurface)
            .then(rim)
            .clickable(
                interactionSource = interactions,
                indication = null,
                onClick = onToggle,
            )
            .semantics { selected = row.checked }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        row.iconRes?.let { icon ->
            SpatialGlyph(iconRes = icon, tint = HoloVoiceTokens.SelfSky, glyphSize = 20.dp)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(row.titleRes),
                style = HoloVoiceTokens.NameplateLabel,
                color = HoloVoiceTokens.TextPrimary,
                maxLines = 1,
            )
            row.subtitleRes?.let { subtitle ->
                Text(
                    text = stringResource(subtitle),
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.TextMetadata,
                    maxLines = 2,
                )
            }
        }
        HoloSwitch(checked = row.checked)
    }
}

/**
 * Animated switch visual (PICO design 6.3.4 ships Slider but no Switch). The interactive
 * semantics live on the enclosing [ToggleSettingsRow].
 */
@Composable
internal fun HoloSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val thumbStart by animateDpAsState(
        targetValue = if (checked) 25.dp else 3.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "holoSwitchThumb",
    )
    Box(
        modifier = modifier
            .width(52.dp)
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(if (checked) HoloVoiceTokens.SelfSky else HoloVoiceTokens.SlateGlassChip),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = thumbStart)
                .size(24.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
private fun PrivacySummaryContent(
    onBack: () -> Unit,
    onOpenFullPolicy: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
        // Contract A-T10: entry to the full bilingual hosted policy (opened in the system browser
        // via HoloVoiceOsHooks.openPrivacyPolicy; the URL constant lives in the hooks layer).
        CaptionButton(
            label = R.string.settings_privacy_full_policy,
            onClick = onOpenFullPolicy,
            primary = true,
            icon = R.drawable.ic_hv_info,
        )
        Text(
            text = stringResource(R.string.settings_privacy_body),
            style = HoloVoiceTokens.TranslationBody,
            color = HoloVoiceTokens.TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CaptionButton(R.string.settings_back, onBack, primary = true)
        }
    }
}

/**
 * Full-width settings row shell with the shared light glass surface and a gaze/focus/high-contrast
 * rim; the row keeps the 60dp minimum hit target from [HoloVoiceTokens.HitMin].
 */
@Composable
private fun SettingsRowShell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val rim = if (focused || hovered || highContrastControls()) {
        Modifier.border(2.dp, HoloVoiceTokens.SelfSky, RoundedCornerShape(HoloVoiceTokens.PillCorner))
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .heightIn(min = HoloVoiceTokens.HitMin)
            .spatialGlass(RoundedCornerShape(HoloVoiceTokens.PillCorner), HoloVoiceTokens.GlassSurface)
            .then(rim)
            .clickable(
                interactionSource = interactions,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        content()
    }
}
