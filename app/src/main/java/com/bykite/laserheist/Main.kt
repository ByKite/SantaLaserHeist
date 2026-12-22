package com.bykite.laserheist

import com.bykite.laserheist.ui.LaserHeistStage
import com.pico.spatial.ui.foundation.dsl.DefaultStage
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope

fun mainApp(scope: SpatialAppScope) = with(scope) {
    DefaultStage {
        LaserHeistStage()
    }
}
