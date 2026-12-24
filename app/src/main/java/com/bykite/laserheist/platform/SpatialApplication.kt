package com.bykite.laserheist.platform

import android.app.Application
import com.bykite.laserheist.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        HeistSessionBridge.ensureLoaded(this)
        launch(::mainApp)
    }
}
