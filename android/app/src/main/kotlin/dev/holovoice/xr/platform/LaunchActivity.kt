package dev.holovoice.xr.platform

import android.content.Intent
import android.os.Bundle
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import dev.holovoice.xr.hooks.HoloVoiceOsHooks
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.state.HoloVoiceController

/**
 * Spatial Launcher Activity handling deep links (`holovoice://`) and PICO OS 6 App Function intents.
 */
class LaunchActivity : SpatialLaunchActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val controller = HoloVoiceController.shared
        when (val cmd = HoloVoiceOsHooks.resolveIntent(intent)) {
            HoloVoiceOsHooks.Command.OpenSpatialMr -> controller.switchMode(DisplayMode.SPATIAL_MR)
            HoloVoiceOsHooks.Command.OpenGalgame -> controller.switchMode(DisplayMode.GALGAME_VN)
            HoloVoiceOsHooks.Command.OpenTranscript -> controller.switchMode(DisplayMode.FEISHU_CALM)
            HoloVoiceOsHooks.Command.EnrollVoice -> controller.openVoiceprintModal()
            HoloVoiceOsHooks.Command.StartDemo -> controller.restartSession()
            is HoloVoiceOsHooks.Command.ConnectDaemon -> {
                controller.openProviderModal()
                controller.updateProviderDraft { it.copy(draftDaemonUrl = cmd.daemonUrl) }
            }
            null -> Unit
        }
    }
}
