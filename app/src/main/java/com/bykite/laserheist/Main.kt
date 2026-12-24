package com.bykite.laserheist

import com.bykite.laserheist.ui.LaserHeistImmersionStage
import com.bykite.laserheist.ui.LaserHeistLobbyWindow
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode

const val HEIST_STAGE_ID = "christmas_vault_stage"

fun mainApp(scope: SpatialAppScope) = with(scope) {
    DefaultWindowContainer {
        LaserHeistLobbyWindow()
    }
    Stage(
        id = HEIST_STAGE_ID,
        upperLimbRenderMode = UpperLimbRenderMode.Visible,
    ) {
        LaserHeistImmersionStage()
    }
}
