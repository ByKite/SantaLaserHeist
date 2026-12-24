package com.bykite.laserheist.platform

import android.content.Context
import com.bykite.laserheist.core.CorridorPreset
import com.bykite.laserheist.core.LevelCatalog
import com.bykite.laserheist.core.MissionRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HeistLobbyConfig(
    val missionId: Int = 1,
    val preset: CorridorPreset = CorridorPreset.STANDARD,
    val cleanShotMode: Boolean = false,
    val muted: Boolean = false,
    val records: Map<Int, MissionRecord> = emptyMap(),
    val inStage: Boolean = false,
    val stageForeground: Boolean = false,
) {
    val totalZeroTouchMissions: Int get() = records.values.count { it.zeroTouchCleared }
}

/**
 * Shared cross-container state bridging the Mixed-Reality Passthrough Lobby Window
 * (`DefaultWindowContainer`) and the Full-Immersion Christmas Vault Stage (`Stage`).
 */
object HeistSessionBridge {
    private var initialized = false
    private var store: HeistRecordStore? = null

    private val _config = MutableStateFlow(HeistLobbyConfig())
    val config: StateFlow<HeistLobbyConfig> = _config.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val s = HeistRecordStore(context.applicationContext)
            store = s
            _config.value = HeistLobbyConfig(
                missionId = 1,
                preset = s.loadPreset(),
                cleanShotMode = false,
                muted = s.loadMuted(),
                records = s.loadRecords(),
                inStage = false,
                stageForeground = false,
            )
            initialized = true
        }
    }

    fun selectMission(missionId: Int) {
        val valid = LevelCatalog.getMission(missionId).id
        _config.value = _config.value.copy(missionId = valid)
    }

    fun selectPreset(preset: CorridorPreset) {
        _config.value = _config.value.copy(preset = preset)
        store?.savePreset(preset)
    }

    fun toggleCleanShotMode() {
        _config.value = _config.value.copy(cleanShotMode = !_config.value.cleanShotMode)
    }

    fun setMuted(muted: Boolean) {
        _config.value = _config.value.copy(muted = muted)
        store?.saveMuted(muted)
    }

    fun toggleMuted() = setMuted(!_config.value.muted)

    fun setInStage(active: Boolean) {
        _config.value = _config.value.copy(
            inStage = active,
            stageForeground = if (active) _config.value.stageForeground else false,
        )
    }

    fun setStageForeground(foreground: Boolean) {
        _config.value = _config.value.copy(stageForeground = foreground)
    }

    fun syncFromStage(missionId: Int, records: Map<Int, MissionRecord>) {
        _config.value = _config.value.copy(
            missionId = LevelCatalog.getMission(missionId).id,
            records = records,
        )
        store?.saveRecords(records)
    }
}
