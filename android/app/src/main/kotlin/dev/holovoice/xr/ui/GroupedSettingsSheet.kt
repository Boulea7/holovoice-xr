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
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.R
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * T10 — grouped settings page replacing the old horizontal gear popover:
 * six groups (source/backend, captions/translation, voiceprint, phone companion,
 * windows/full stage, permissions/privacy), real Switch controls with selected state,
 * >= 60dp hit targets and gaze/focus hover rings. The privacy group opens an in-sheet
 * data-practices summary; the canonical hosted policy arrives with T07 (contract A-T10).
 */
@Composable
fun GroupedSettingsSheet(
    state: HoloVoiceUiState,
    onClose: () -> Unit,
    onAction: (SettingsAction) -> Unit,
    onToggleBilingual: () -> Unit,
) {
    var page by remember { mutableStateOf(SettingsPageState()) }
    var privacyOpen by remember { mutableStateOf(false) }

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
                if (page.openSection != null && !privacyOpen) {
                    CaptionIconButton(
                        label = R.string.settings_back,
                        glyph = R.drawable.ic_hv_chevron_left,
                        active = false,
                        onClick = { page = page.backToGroups() },
                    )
                }
                Text(
                    text = stringResource(
                        when {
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
                privacyOpen -> PrivacySummaryContent(onBack = { privacyOpen = false })
                page.openSection == null -> GroupList(onOpenGroup = { section -> page = page.open(section) })
                else -> SectionRows(
                    section = page.openSection!!,
                    state = state,
                    onRowClick = { row ->
                        when (row.action) {
                            SettingsAction.OPEN_PRIVACY_SUMMARY -> privacyOpen = true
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
private fun PrivacySummaryContent(onBack: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(HoloVoiceTokens.GapMin)) {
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
