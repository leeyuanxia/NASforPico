package com.homenas.pico.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.homenas.pico.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}
