package dev.holovoice.xr.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import dev.holovoice.xr.holoVoiceSpatialApp
import dev.holovoice.xr.spatial.SpatialAnchoringCoordinator
import dev.holovoice.xr.state.HoloVoiceController

/**
 * Spatial Application entrypoint for HoloVoice XR on PICO OS 6 (Spatial Compose 6.3.4).
 */
class HoloVoiceSpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        HoloVoiceController.shared.initialize(this)
        SpatialAnchoringCoordinator.shared.start(this, HoloVoiceController.shared)
        launch(::holoVoiceSpatialApp)
    }
}
