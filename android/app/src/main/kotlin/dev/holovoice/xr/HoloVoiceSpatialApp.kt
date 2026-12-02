package dev.holovoice.xr

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Immersion
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.platform.resize.ContainerResizeType
import dev.holovoice.xr.state.HoloVoiceController
import dev.holovoice.xr.ui.DetachedTranscriptWindow
import dev.holovoice.xr.ui.FullMrStageContent
import dev.holovoice.xr.ui.HoloVoiceMainWindow

const val MAIN_WINDOW_ID = "holovoice_main_window"
const val TRANSCRIPT_POPOUT_WINDOW_ID = "holovoice_transcript_window"
const val MR_FULL_STAGE_ID = "holovoice_mr_stage"

/**
 * Multi-container PICO OS 6 Spatial Compose 6.3.4 app graph for HoloVoice XR:
 * 1. `DefaultWindowContainer`: Main Cloud Crystal HUD (Spatial MR / Galgame / Feishu Calm modes)
 * 2. `WindowContainer` (`holovoice_transcript_window`): Detached Feishu Calm Transcript & Export companion window
 * 3. `Stage` (`holovoice_mr_stage`): Passthrough-first Full Space MR Stage for SensePack `WorldAnchor` placement
 */
fun holoVoiceSpatialApp(scope: SpatialAppScope) = with(scope) {
    val controller = HoloVoiceController.shared

    DefaultWindowContainer {
        PicoTheme {
            HoloVoiceMainWindow(
                controller = controller,
                modifier = Modifier.windowConstraints(minWidth = 1040.dp, minHeight = 660.dp),
            )
        }
    }

    WindowContainer(
        id = TRANSCRIPT_POPOUT_WINDOW_ID,
        resizeType = ContainerResizeType.ContentSize,
        defaultSize = WindowContainerSize(width = 920.dp, height = 680.dp),
        form = Form.Planar,
        worldScale = WorldScale.Dynamic,
        enableMaterialBackground = true,
    ) {
        PicoTheme {
            DetachedTranscriptWindow(
                controller = controller,
                modifier = Modifier.windowConstraints(minWidth = 760.dp, minHeight = 520.dp),
            )
        }
    }

    Stage(
        id = MR_FULL_STAGE_ID,
        immersion = Immersion(0, 0, 25),
    ) {
        PicoTheme {
            FullMrStageContent(controller = controller)
        }
    }
}
