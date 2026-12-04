package dev.holovoice.xr

import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.hooks.HoloVoiceOsHooks
import dev.holovoice.xr.model.OnDeviceModelStatus
import dev.holovoice.xr.state.CaptionStateMachine
import dev.holovoice.xr.state.HoloVoiceUiState
import dev.holovoice.xr.ui.HoloVoiceTokens
import dev.holovoice.xr.ui.SettingsAction
import dev.holovoice.xr.ui.SettingsCatalog
import dev.holovoice.xr.ui.SettingsPageState
import dev.holovoice.xr.ui.SettingsRow
import dev.holovoice.xr.ui.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 — grouped settings catalog coverage, switch selected-state binding, navigation state and
 * the 60dp hit-target floor. The Compose sheet itself is thin rendering over this model.
 */
class SettingsCatalogTest {

    private fun actionRows(section: SettingsSection, state: HoloVoiceUiState): List<SettingsRow.ActionRow> =
        SettingsCatalog.rowsFor(section, state).filterIsInstance<SettingsRow.ActionRow>()

    private fun toggleRows(section: SettingsSection, state: HoloVoiceUiState): List<SettingsRow.ToggleRow> =
        SettingsCatalog.rowsFor(section, state).filterIsInstance<SettingsRow.ToggleRow>()

    @Test
    fun sixGroupsCoverTheRequiredSettingsAreasInOrder() {
        assertEquals(
            listOf(
                "source_audio",
                "caption_translation",
                "voiceprint",
                "phone_companion",
                "window_stage",
                "permissions_privacy",
            ),
            SettingsCatalog.groups().map { it.id },
        )
        SettingsCatalog.groups().forEach { group ->
            assertTrue(group.titleRes != 0)
            assertTrue(group.iconRes != 0)
        }
    }

    @Test
    fun everyGroupHasRowsAndRoutesToTheExpectedActions() {
        val state = HoloVoiceUiState()
        SettingsSection.entries.forEach { section ->
            val rows = SettingsCatalog.rowsFor(section, state)
            assertTrue("$section should have rows", rows.isNotEmpty())
            rows.forEach { row -> assertTrue(row.titleRes != 0) }
        }

        assertTrue(actionRows(SettingsSection.SOURCE_AUDIO, state).map { it.action }
            .contains(SettingsAction.OPEN_PROVIDERS))

        val captionToggles = toggleRows(SettingsSection.CAPTION_TRANSLATION, state)
        assertEquals(1, captionToggles.size)
        assertEquals(SettingsAction.TOGGLE_BILINGUAL, captionToggles.single().action)

        assertTrue(actionRows(SettingsSection.VOICEPRINT, state).map { it.action }
            .contains(SettingsAction.OPEN_VOICEPRINT))
        assertTrue(actionRows(SettingsSection.PHONE_COMPANION, state).map { it.action }
            .contains(SettingsAction.OPEN_COMPANION))

        val windowActions = actionRows(SettingsSection.WINDOW_STAGE, state).map { it.action }
        assertTrue(windowActions.contains(SettingsAction.OPEN_DETACHED_WINDOW))
        assertTrue(windowActions.contains(SettingsAction.OPEN_FULL_STAGE))

        val privacyActions = actionRows(SettingsSection.PERMISSIONS_PRIVACY, state).map { it.action }
        assertTrue(privacyActions.contains(SettingsAction.REQUEST_CAMERA))
        assertTrue(privacyActions.contains(SettingsAction.OPEN_APP_SETTINGS))
        assertTrue(privacyActions.contains(SettingsAction.OPEN_PRIVACY_SUMMARY))
    }

    @Test
    fun bilingualSwitchCheckedStateFollowsTheStateMachine() {
        val machine = CaptionStateMachine()
        val initial = machine.initialState()
        val row = toggleRows(SettingsSection.CAPTION_TRANSLATION, initial).single { it.id == "toggle_bilingual" }
        assertTrue("bilingual defaults on", row.checked)

        val toggledOff = machine.toggleBilingual(initial)
        val offRow = toggleRows(SettingsSection.CAPTION_TRANSLATION, toggledOff).single { it.id == "toggle_bilingual" }
        assertFalse(offRow.checked)

        val toggledOnAgain = machine.toggleBilingual(toggledOff)
        assertTrue(toggleRows(SettingsSection.CAPTION_TRANSLATION, toggledOnAgain).single().checked)
    }

    @Test
    fun voiceprintAndCameraSubtitlesReflectGrantedState() {
        val notEnrolled = HoloVoiceUiState()
        val voiceRow = actionRows(SettingsSection.VOICEPRINT, notEnrolled).single { it.id == "open_voiceprint" }
        assertEquals(R.string.settings_voiceprint_not_enrolled, voiceRow.subtitleRes)

        val enrolledState = HoloVoiceUiState(
            speakers = listOf(SpeakerClusteringEngine.defaultSelfSpeaker().copy(enrolled = true)),
        )
        val enrolledRow = actionRows(SettingsSection.VOICEPRINT, enrolledState).single { it.id == "open_voiceprint" }
        assertEquals(R.string.settings_voiceprint_enrolled, enrolledRow.subtitleRes)

        val cameraOff = actionRows(SettingsSection.PERMISSIONS_PRIVACY, HoloVoiceUiState())
            .single { it.id == "request_camera" }
        assertNull(cameraOff.subtitleRes)

        val cameraOn = actionRows(
            SettingsSection.PERMISSIONS_PRIVACY,
            HoloVoiceUiState(cameraPermissionGranted = true),
        ).single { it.id == "request_camera" }
        assertEquals(R.string.perm_camera_granted, cameraOn.subtitleRes)
    }

    @Test
    fun navigationStateMovesBetweenGroupsAndBackImmutably() {
        val page = SettingsPageState()
        assertNull(page.openSection)

        val opened = page.open(SettingsSection.VOICEPRINT)
        assertEquals(SettingsSection.VOICEPRINT, opened.openSection)
        // The original state is unchanged (Compose state holder replaces the value).
        assertNull(page.openSection)

        val back = opened.backToGroups()
        assertNull(back.openSection)
    }

    @Test
    fun settingsHitTargetsMeetThe60DpMinimum() {
        assertTrue(HoloVoiceTokens.HitMin.value >= 60f)
    }

    @Test
    fun sourceGroupOffersInAppModelSetupAndReflectsReadyState() {
        // Contract A-T09 / C-T23: the source/backend group hosts the C-T23 ModelSetupScreen entry.
        val missing = HoloVoiceUiState()
        val modelRow = actionRows(SettingsSection.SOURCE_AUDIO, missing)
            .single { it.id == "offline_models_setup" }
        assertEquals(SettingsAction.OPEN_MODEL_SETUP, modelRow.action)
        assertEquals(R.string.settings_offline_models_missing, modelRow.subtitleRes)
        assertTrue(modelRow.titleRes != 0)

        val ready = HoloVoiceUiState(modelStatus = OnDeviceModelStatus(ready = true))
        val readyRow = actionRows(SettingsSection.SOURCE_AUDIO, ready)
            .single { it.id == "offline_models_setup" }
        assertEquals(R.string.settings_offline_models_ready, readyRow.subtitleRes)
    }

    @Test
    fun privacyFullPolicyEntryUsesHttpsRepositoryDocument() {
        // Contract A-T10: the in-sheet privacy panel opens the bilingual policy via an HTTPS URL
        // held in the hooks layer (the operator may swap it for the hosted store URL per D-T07).
        val url = HoloVoiceOsHooks.PRIVACY_POLICY_URL
        assertTrue("privacy URL must be https: $url", url.startsWith("https://"))
        assertTrue("privacy URL must point at the bilingual PRIVACY.md: $url", url.contains("docs/PRIVACY.md"))
        assertTrue(R.string.settings_privacy_full_policy != 0)
        assertTrue(R.string.model_setup_download != 0)
    }
}
