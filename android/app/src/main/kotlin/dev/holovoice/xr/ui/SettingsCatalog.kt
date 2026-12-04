package dev.holovoice.xr.ui

import androidx.annotation.StringRes
import dev.holovoice.xr.R
import dev.holovoice.xr.state.HoloVoiceUiState

/**
 * T10 — grouped settings catalog. The gear popover is replaced by a six-group settings page
 * (source/backend, captions/translation, voiceprint, phone companion, windows/full stage,
 * permissions/privacy). The catalog is a pure descriptor over [HoloVoiceUiState] so group
 * coverage, routing actions and switch checked-state are JVM-testable; the Compose sheet only
 * renders rows and forwards [SettingsAction]s.
 */
enum class SettingsSection(
    val id: String,
    @StringRes val titleRes: Int,
    @get:androidx.annotation.DrawableRes val iconRes: Int,
) {
    SOURCE_AUDIO("source_audio", R.string.settings_section_source, R.drawable.ic_hv_mic),
    CAPTION_TRANSLATION("caption_translation", R.string.settings_section_captions, R.drawable.ic_hv_translate),
    VOICEPRINT("voiceprint", R.string.settings_section_voiceprint, R.drawable.ic_hv_voiceprint),
    PHONE_COMPANION("phone_companion", R.string.settings_section_phone, R.drawable.ic_hv_galgame),
    WINDOW_STAGE("window_stage", R.string.settings_section_window, R.drawable.ic_hv_spatial),
    PERMISSIONS_PRIVACY("permissions_privacy", R.string.settings_section_privacy, R.drawable.ic_hv_settings),
}

/** External routing actions handled by the window/controller layer. */
enum class SettingsAction {
    OPEN_PROVIDERS,
    TOGGLE_BILINGUAL,
    OPEN_APPEARANCE,
    OPEN_VOICEPRINT,
    /** T15 speaker management panel (rename, color, merge unknown speakers). */
    OPEN_SPEAKERS,
    OPEN_COMPANION,
    OPEN_DETACHED_WINDOW,
    OPEN_FULL_STAGE,
    /** C-T23 / A-T09: full in-app ModelSetupScreen (download/verify/extract offline models). */
    OPEN_MODEL_SETUP,
    REQUEST_CAMERA,
    OPEN_APP_SETTINGS,
    /** T17 recognition language + hotword/terminology panel (handled inside the settings sheet). */
    OPEN_RECOGNITION,
    /** Handled inside the settings sheet by the privacy summary panel (T07 canonical policy URL follows via contract A-T10). */
    OPEN_PRIVACY_SUMMARY,
}

sealed interface SettingsRow {
    val id: String
    @get:StringRes
    val titleRes: Int
    @get:StringRes
    val subtitleRes: Int?
    @get:androidx.annotation.DrawableRes
    val iconRes: Int?

    data class ActionRow(
        override val id: String,
        override val titleRes: Int,
        val action: SettingsAction,
        override val subtitleRes: Int? = null,
        override val iconRes: Int? = null,
    ) : SettingsRow

    data class ToggleRow(
        override val id: String,
        override val titleRes: Int,
        val checked: Boolean,
        val action: SettingsAction = SettingsAction.TOGGLE_BILINGUAL,
        override val subtitleRes: Int? = null,
        override val iconRes: Int? = null,
    ) : SettingsRow
}

/** Pure navigation state for the settings sheet (group list <-> one group). */
data class SettingsPageState(val openSection: SettingsSection? = null) {
    fun open(section: SettingsSection): SettingsPageState = copy(openSection = section)
    fun backToGroups(): SettingsPageState = copy(openSection = null)
}

object SettingsCatalog {

    fun groups(): List<SettingsSection> = SettingsSection.entries

    fun rowsFor(section: SettingsSection, state: HoloVoiceUiState): List<SettingsRow> = when (section) {
        SettingsSection.SOURCE_AUDIO -> listOf(
            SettingsRow.ActionRow(
                id = "source_providers",
                titleRes = R.string.action_providers,
                action = SettingsAction.OPEN_PROVIDERS,
                subtitleRes = HoloVoiceTokens.tierLabelRes(state.activeComputeTier),
                iconRes = R.drawable.ic_hv_settings,
            ),
            SettingsRow.ActionRow(
                id = "offline_models_setup",
                titleRes = R.string.settings_offline_models,
                action = SettingsAction.OPEN_MODEL_SETUP,
                subtitleRes = if (state.modelStatus.ready) {
                    R.string.settings_offline_models_ready
                } else {
                    R.string.settings_offline_models_missing
                },
                iconRes = R.drawable.ic_hv_spatial,
            ),
        )

        SettingsSection.CAPTION_TRANSLATION -> listOf(
            SettingsRow.ToggleRow(
                id = "toggle_bilingual",
                titleRes = R.string.settings_bilingual,
                checked = state.providerConfig.bilingualEnabled,
                iconRes = R.drawable.ic_hv_translate,
            ),
            SettingsRow.ActionRow(
                id = "caption_appearance",
                titleRes = R.string.settings_appearance,
                action = SettingsAction.OPEN_APPEARANCE,
                subtitleRes = R.string.settings_appearance_hint,
                iconRes = R.drawable.ic_hv_spatial,
            ),
            SettingsRow.ActionRow(
                id = "caption_recognition",
                titleRes = R.string.settings_recognition,
                action = SettingsAction.OPEN_RECOGNITION,
                subtitleRes = R.string.settings_recognition_hint,
                iconRes = R.drawable.ic_hv_translate,
            ),
            SettingsRow.ActionRow(
                id = "translation_config",
                titleRes = R.string.provider_translation_section,
                action = SettingsAction.OPEN_PROVIDERS,
                subtitleRes = R.string.provider_advanced,
                iconRes = R.drawable.ic_hv_translate,
            ),
        )

        SettingsSection.VOICEPRINT -> listOf(
            SettingsRow.ActionRow(
                id = "open_voiceprint",
                titleRes = R.string.action_register_voice,
                action = SettingsAction.OPEN_VOICEPRINT,
                subtitleRes = if (state.selfSpeaker.enrolled) {
                    R.string.settings_voiceprint_enrolled
                } else {
                    R.string.settings_voiceprint_not_enrolled
                },
                iconRes = R.drawable.ic_hv_voiceprint,
            ),
            SettingsRow.ActionRow(
                id = "manage_speakers",
                titleRes = R.string.speaker_manage_title,
                action = SettingsAction.OPEN_SPEAKERS,
                subtitleRes = R.string.speaker_manage_hint,
                iconRes = R.drawable.ic_hv_galgame,
            ),
        )

        SettingsSection.PHONE_COMPANION -> listOf(
            SettingsRow.ActionRow(
                id = "open_companion",
                titleRes = R.string.action_phone_companion,
                action = SettingsAction.OPEN_COMPANION,
                subtitleRes = if (state.phoneCompanionConnected) {
                    R.string.settings_phone_connected
                } else {
                    R.string.companion_waiting
                },
                iconRes = R.drawable.ic_hv_galgame,
            ),
        )

        SettingsSection.WINDOW_STAGE -> listOf(
            SettingsRow.ActionRow(
                id = "open_detached_window",
                titleRes = R.string.action_popout_transcript,
                action = SettingsAction.OPEN_DETACHED_WINDOW,
                iconRes = R.drawable.ic_hv_transcript,
            ),
            SettingsRow.ActionRow(
                id = "open_full_stage",
                titleRes = R.string.action_full_stage,
                action = SettingsAction.OPEN_FULL_STAGE,
                iconRes = R.drawable.ic_hv_spatial,
            ),
        )

        SettingsSection.PERMISSIONS_PRIVACY -> listOf(
            SettingsRow.ActionRow(
                id = "request_camera",
                titleRes = R.string.perm_grant_camera,
                action = SettingsAction.REQUEST_CAMERA,
                subtitleRes = if (state.cameraPermissionGranted) R.string.perm_camera_granted else null,
                iconRes = R.drawable.ic_hv_camera,
            ),
            SettingsRow.ActionRow(
                id = "open_app_settings",
                titleRes = R.string.perm_system_settings,
                action = SettingsAction.OPEN_APP_SETTINGS,
                iconRes = R.drawable.ic_hv_settings,
            ),
            SettingsRow.ActionRow(
                id = "privacy_summary",
                titleRes = R.string.settings_privacy_policy,
                action = SettingsAction.OPEN_PRIVACY_SUMMARY,
                iconRes = R.drawable.ic_hv_transcript,
            ),
        )
    }
}
