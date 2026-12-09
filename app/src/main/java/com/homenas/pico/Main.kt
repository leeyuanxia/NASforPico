package com.homenas.pico

import androidx.compose.ui.unit.dp
import com.homenas.pico.content.Cinema3DStage
import com.homenas.pico.content.HomePage
import com.homenas.pico.content.Media3DVolumeWindow
import com.homenas.pico.ui.theme.NasTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.VolumeAlignment
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.platform.resize.CaptionBarType

internal const val NAS_MAIN_WINDOW = "NasMainWindow"
internal const val NAS_VOLUME_WINDOW = "NasMedia3DVolume"
internal const val NAS_STAGE = "NasCinema3DStage"
internal val NAS_VOLUME_DEPTH = 420.dp

fun mainApp(scope: SpatialAppScope) = with(scope) {
    DefaultWindowContainer {
        NasTheme {
            HomePage()
        }
    }
    WindowContainer(
        id = NAS_VOLUME_WINDOW,
        form = Form.Volumetric,
        defaultSize = WindowContainerSize(1080.dp, 780.dp, NAS_VOLUME_DEPTH),
        volumeAlignment = VolumeAlignment.Tilted,
        defaultCaptionBarType = CaptionBarType.Default,
        enableMaterialBackground = false,
    ) {
        NasTheme {
            Media3DVolumeWindow()
        }
    }
    Stage(id = NAS_STAGE) {
        NasTheme {
            Cinema3DStage()
        }
    }
}
