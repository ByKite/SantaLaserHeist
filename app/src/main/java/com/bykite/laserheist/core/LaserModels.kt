package com.bykite.laserheist.core

enum class CorridorPreset(
    val labelZh: String,
    val sizeHintZh: String,
    val lengthM: Float,
    val widthM: Float,
) {
    COMPACT("宿舍紧凑", "2.1m", 2.15f, 1.95f),
    STANDARD("客厅标准", "2.8m", 2.85f, 2.40f),
    CHALLENGE("大空间", "3.6m", 3.60f, 2.85f),
}

enum class LaserColor {
    CRIMSON,
    EMERALD,
    GOLD,
}

sealed class LaserBehavior {
    data object Static : LaserBehavior()

    data class SweepVertical(
        val amplitudeM: Float,
        val speedRadPerSec: Float,
        val phaseRad: Float = 0f,
    ) : LaserBehavior()

    data class SweepHorizontal(
        val amplitudeZFrac: Float,
        val speedRadPerSec: Float,
        val phaseRad: Float = 0f,
    ) : LaserBehavior()

    /**
     * Rhythmic security laser cycle:
     *  - `[0, onSec)`: LETHAL active beam (`intensity = 1.0`)
     *  - `[onSec, onSec + offSec)`: SAFE open pass-through window (`intensity = 0.0`)
     *  - `[onSec + offSec, total)`: SAFE blinking pre-arming telegraph (`intensity = 0.35`, `isWarning = true`)
     */
    data class Pulse(
        val onSec: Float,
        val offSec: Float,
        val warnSec: Float,
        val phaseOffsetSec: Float = 0f,
    ) : LaserBehavior() {
        val cycleSec: Float get() = (onSec + offSec + warnSec).coerceAtLeast(0.5f)
    }
}

data class CorridorPoint(
    val u: Float,
    val yM: Float,
    val zFrac: Float,
)

data class LaserSpec(
    val a: CorridorPoint,
    val b: CorridorPoint,
    val color: LaserColor,
    val behavior: LaserBehavior = LaserBehavior.Static,
    val escapeOnly: Boolean = false,
)

data class MissionSpec(
    val id: Int,
    val titleZh: String,
    val subtitleZh: String,
    val stars: Int,
    val parTimeSec: Float,
    val lasers: List<LaserSpec>,
)

enum class HeistPhase {
    LOBBY,
    ARMING,
    INFILTRATE,
    ESCAPE_RED_ALERT,
    VICTORY,
}

enum class HeistGrade(val code: String, val badgeZh: String) {
    S("S", "零触碰圣诞神偷"),
    A("A", "极速夜行大盗"),
    B("B", "平安夜惊险逃脱"),
}

enum class BodyPart(val labelZh: String) {
    HEAD("头部"),
    TORSO("身体"),
    LEFT_HAND("左手"),
    RIGHT_HAND("右手"),
}

data class EvaluatedLaser(
    val index: Int,
    val spec: LaserSpec,
    val startWorld: Vec3,
    val endWorld: Vec3,
    val activeColor: LaserColor,
    val intensity: Float,
    val isLethal: Boolean,
    val isWarning: Boolean,
    val isVisible: Boolean,
    val proximityRatio: Float,
    val closestBeamPoint: Vec3,
    val hitFlash: Float,
    val beamExtendFrac: Float = 1f,
)

data class MissionRecord(
    val bestTimeSec: Float,
    val bestGrade: HeistGrade,
    val zeroTouchCleared: Boolean,
    val bestNearMissCount: Int = 0,
)

data class HeistUiState(
    val phase: HeistPhase = HeistPhase.LOBBY,
    val missionId: Int = 1,
    val missionTitleZh: String = LevelCatalog.getMission(1).titleZh,
    val missionSubtitleZh: String = LevelCatalog.getMission(1).subtitleZh,
    val missionStars: Int = LevelCatalog.getMission(1).stars,
    val preset: CorridorPreset = CorridorPreset.STANDARD,
    val elapsedSec: Float = 0f,
    val armingProgress: Float = 0f,
    val vaultCrackProgress: Float = 0f,
    val alarmCount: Int = 0,
    val lastGrade: HeistGrade? = null,
    val lastClearTimeSec: Float = 0f,
    val cleanShotMode: Boolean = false,
    val bannerZh: String = "调整好房间朝向，点击「开始潜行」点亮激光阵",
    val activeLaserCount: Int = 0,
    val hasStolenGift: Boolean = false,
    val records: Map<Int, MissionRecord> = emptyMap(),
    val nearMissCount: Int = 0,
    val isNewRecord: Boolean = false,
    val bestTimeDeltaSec: Float? = null,
    val totalZeroTouchMissions: Int = 0,
    val waitingForStartPad: Boolean = false,
)

sealed class HeistEvent {
    data class LaserIgnite(val centerPos: Vec3) : HeistEvent()
    data class ProximityBuzz(val pos: Vec3, val ratio: Float) : HeistEvent()
    data class LaserTripped(val pos: Vec3, val laserIndex: Int, val part: BodyPart, val alarmCount: Int) : HeistEvent()
    data class NearMiss(val pos: Vec3, val laserIndex: Int, val clearanceCm: Int, val comboCount: Int) : HeistEvent()
    data class VaultCrackTick(val step: Int, val vaultPos: Vec3) : HeistEvent()
    data class VaultUnlocked(val vaultPos: Vec3) : HeistEvent()
    data class RedAlertPulse(val vaultPos: Vec3) : HeistEvent()
    data class Victory(
        val padPos: Vec3,
        val grade: HeistGrade,
        val elapsedSec: Float,
        val alarms: Int,
        val nearMissCount: Int = 0,
    ) : HeistEvent() {
        val badgeZh: String get() = if (alarms == 0 && nearMissCount >= 2) "极影零触碰" else grade.badgeZh
    }
    data object UiClick : HeistEvent()
}
