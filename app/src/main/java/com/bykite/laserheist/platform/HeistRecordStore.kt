package com.bykite.laserheist.platform

import android.content.Context
import android.content.SharedPreferences
import com.bykite.laserheist.core.CorridorPreset
import com.bykite.laserheist.core.HeistGrade
import com.bykite.laserheist.core.LevelCatalog
import com.bykite.laserheist.core.MissionRecord

/**
 * Resilient local `SharedPreferences` persistence for player mission records and comfort settings.
 * Corrupt or missing keys are safely skipped so startup can never crash.
 */
class HeistRecordStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadRecords(): Map<Int, MissionRecord> {
        val out = LinkedHashMap<Int, MissionRecord>()
        for (mission in LevelCatalog.missions) {
            val id = mission.id
            val timeKey = "rec_${id}_time"
            if (!prefs.contains(timeKey)) continue
            runCatching {
                val time = prefs.getFloat(timeKey, -1f)
                val gradeCode = prefs.getString("rec_${id}_grade", null)
                val grade = HeistGrade.entries.firstOrNull { it.code == gradeCode } ?: return@runCatching
                val zeroTouch = prefs.getBoolean("rec_${id}_zero", false)
                val bestNearMiss = prefs.getInt("rec_${id}_nm", 0).coerceAtLeast(0)
                if (time.isFinite() && time > 0f) {
                    out[id] = MissionRecord(
                        bestTimeSec = time,
                        bestGrade = grade,
                        zeroTouchCleared = zeroTouch,
                        bestNearMissCount = bestNearMiss,
                    )
                }
            }
        }
        return out
    }

    fun saveRecords(records: Map<Int, MissionRecord>) {
        runCatching {
            val editor = prefs.edit()
            for ((id, rec) in records) {
                if (!rec.bestTimeSec.isFinite() || rec.bestTimeSec <= 0f) continue
                editor.putFloat("rec_${id}_time", rec.bestTimeSec)
                editor.putString("rec_${id}_grade", rec.bestGrade.code)
                editor.putBoolean("rec_${id}_zero", rec.zeroTouchCleared)
                editor.putInt("rec_${id}_nm", rec.bestNearMissCount.coerceAtLeast(0))
            }
            editor.apply()
        }
    }

    fun loadPreset(): CorridorPreset {
        val saved = runCatching { prefs.getString(KEY_PRESET, null) }.getOrNull()
        return CorridorPreset.entries.firstOrNull { it.name == saved } ?: CorridorPreset.STANDARD
    }

    fun savePreset(preset: CorridorPreset) {
        runCatching { prefs.edit().putString(KEY_PRESET, preset.name).apply() }
    }

    fun loadMuted(): Boolean = runCatching { prefs.getBoolean(KEY_MUTED, false) }.getOrDefault(false)

    fun saveMuted(muted: Boolean) {
        runCatching { prefs.edit().putBoolean(KEY_MUTED, muted).apply() }
    }

    companion object {
        private const val PREFS_NAME = "laser_heist_prefs_v1"
        private const val KEY_PRESET = "pref_corridor_preset"
        private const val KEY_MUTED = "pref_audio_muted"
    }
}
