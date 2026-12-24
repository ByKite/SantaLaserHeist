package com.bykite.laserheist.core

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure Kotlin deterministic state machine for 《圣诞大盗：激光潜行》:
 *  - Manages the 2-phase spy heist loop (`LOBBY -> ARMING -> INFILTRATE -> ESCAPE_RED_ALERT -> VICTORY`).
 *  - Evaluates animated lasers (static, vertical/horizontal sweep, rhythmic pulse, Red Alert overdrive).
 *  - Enforces 1.05s mercy invulnerability on alarm trip so one graze never double-counts.
 *  - Evaluates hand/head Vault cracking (`0.50s` reach-in) & Start Pad extraction (`horizontalDist <= 0.58m`).
 */
class HeistGameController {
    var corridor: CorridorFrame = CorridorFrame(
        origin = Vec3(0f, 0f, 0f),
        forward = Vec3.FORWARD,
        right = Vec3.RIGHT,
        lengthM = CorridorPreset.STANDARD.lengthM,
        widthM = CorridorPreset.STANDARD.widthM,
    )
        private set

    var uiState: HeistUiState = HeistUiState()
        private set

    var evaluatedLasers: List<EvaluatedLaser> = emptyList()
        private set

    private var mission = LevelCatalog.getMission(uiState.missionId)
    private var rawEndpoints = emptyList<Pair<Vec3, Vec3>>()
    private var missionClockSec = 0.0
    private var laserAnimClockSec = 0.0
    private var armingElapsedSec = 0f
    private var mercyCooldownSec = 0f
    private var proximitySoundCooldownSec = 0f
    private var redAlertPulseTimerSec = 0f
    private var vaultCrackSec = 0f
    private var vaultPinchLatchSec = 0f
    private var vaultPinchAllowRemote = false
    private var vaultTick = 0
    private var hasExitedStartPadForRun = false
    private var prevBody: BodyPoseSample? = null
    private val collisions = BodyCollisionSolver.Buffer()
    private val beamFlashTimers = FloatArray(LevelCatalog.MAX_POOL_LASERS)
    private val ignitionSec = FloatArray(LevelCatalog.MAX_POOL_LASERS)
    private val minClearance = FloatArray(LevelCatalog.MAX_POOL_LASERS)
    private val closestPass = Array(LevelCatalog.MAX_POOL_LASERS) { Vec3.ZERO }
    private val lastContactSec = DoubleArray(LevelCatalog.MAX_POOL_LASERS)
    private val lastNearMissSec = DoubleArray(LevelCatalog.MAX_POOL_LASERS)
    private val records = LinkedHashMap<Int, MissionRecord>()
    private val eventQueue = ArrayList<HeistEvent>(16)

    init {
        refreshLayout()
    }

    fun drainEvents(): List<HeistEvent> {
        if (eventQueue.isEmpty()) return emptyList()
        val copy = ArrayList(eventQueue)
        eventQueue.clear()
        return copy
    }

    fun importRecords(saved: Map<Int, MissionRecord>) {
        records.clear()
        for (mission in LevelCatalog.missions) {
            val record = saved[mission.id] ?: continue
            if (record.bestTimeSec.isFinite() && record.bestTimeSec > 0f && record.bestNearMissCount >= 0) {
                records[mission.id] = record
            }
        }
        uiState = uiState.copy(
            records = exportRecords(),
            totalZeroTouchMissions = records.values.count { it.zeroTouchCleared },
        )
    }

    fun exportRecords(): Map<Int, MissionRecord> = records.toMap()

    /** Restores the room size silently, retaining any pose already supplied by the host. */
    fun setInitialPreset(preset: CorridorPreset) {
        if (uiState.phase != HeistPhase.LOBBY) return
        uiState = uiState.copy(preset = preset)
        corridor = corridor.copy(lengthM = preset.lengthM, widthM = preset.widthM)
        refreshLayout()
    }

    fun recenterCorridor(
        headPos: Vec3,
        headForward: Vec3,
        floorY: Float?,
        maxForwardClearanceM: Float? = null,
    ) {
        val preset = uiState.preset
        corridor = CorridorFrame.fromHeadPose(
            headPos = headPos,
            headForward = headForward,
            floorY = floorY,
            lengthM = preset.lengthM,
            widthM = preset.widthM,
            maxForwardClearanceM = maxForwardClearanceM,
        )
        if (corridor.isForwardWallTight && uiState.phase == HeistPhase.LOBBY) {
            uiState = uiState.copy(
                bannerZh = "⚠️ 前方实墙不足 1.83m，请转身面向更开阔方向后点「重置朝向」",
            )
        } else if (!corridor.isForwardWallTight && uiState.phase == HeistPhase.LOBBY && uiState.bannerZh.contains("⚠️")) {
            uiState = uiState.copy(
                bannerZh = "第 ${mission.id} 关 · ${mission.titleZh} 就绪，点击「开始潜行」",
            )
        }
        refreshLayout()
    }

    fun selectMission(missionId: Int) {
        mission = LevelCatalog.getMission(missionId)
        eventQueue.add(HeistEvent.UiClick)
        uiState = uiState.copy(
            missionId = mission.id,
            missionTitleZh = mission.titleZh,
            missionSubtitleZh = mission.subtitleZh,
            missionStars = mission.stars,
            bannerZh = "第 ${mission.id} 关 · ${mission.titleZh}：${mission.subtitleZh}",
        )
        refreshLayout()
        if (uiState.phase != HeistPhase.LOBBY) startMission()
    }

    fun selectPreset(
        preset: CorridorPreset,
        headPos: Vec3,
        headForward: Vec3,
        floorY: Float?,
        maxForwardClearanceM: Float? = null,
    ) {
        eventQueue.add(HeistEvent.UiClick)
        uiState = uiState.copy(
            preset = preset,
            bannerZh = "已切换为「${preset.labelZh} ${preset.sizeHintZh}」激光走廊",
        )
        recenterCorridor(headPos, headForward, floorY, maxForwardClearanceM)
    }

    /**
     * Registers a pinch-tap intent on the Vault so cracking advances organically over real rendered frames
     * (never skipping physics or jumping the mission clock!).
     */
    fun requestVaultPinchLatch(allowRemote: Boolean = false) {
        if (uiState.phase != HeistPhase.INFILTRATE) return
        vaultPinchLatchSec = VAULT_PINCH_LATCH_SEC
        vaultPinchAllowRemote = allowRemote
    }

    fun toggleCleanShotMode() {
        eventQueue.add(HeistEvent.UiClick)
        uiState = uiState.copy(cleanShotMode = !uiState.cleanShotMode)
    }

    fun startMission() {
        // Safety gate: never launch a corridor whose Vault would land inside/behind a scanned real wall (< 1.83m).
        if (corridor.isForwardWallTight) {
            eventQueue.add(HeistEvent.UiClick)
            uiState = uiState.copy(
                phase = HeistPhase.LOBBY,
                armingProgress = 0f,
                waitingForStartPad = false,
                bannerZh = "⚠️ 前方实墙不足 1.83m，无法安全部署金库！请转身面向开阔处点「重置朝向」",
            )
            evaluateLasersAt(0f, HeistPhase.LOBBY, wallAdjuster = null)
            return
        }
        missionClockSec = 0.0
        laserAnimClockSec = 0.0
        armingElapsedSec = 0f
        mercyCooldownSec = 0f
        proximitySoundCooldownSec = 0f
        redAlertPulseTimerSec = 0f
        vaultCrackSec = 0f
        vaultPinchLatchSec = 0f
        vaultPinchAllowRemote = false
        vaultTick = 0
        hasExitedStartPadForRun = false
        prevBody = null
        beamFlashTimers.fill(0f)
        minClearance.fill(Float.POSITIVE_INFINITY)
        lastContactSec.fill(Double.NEGATIVE_INFINITY)
        lastNearMissSec.fill(Double.NEGATIVE_INFINITY)

        uiState = uiState.copy(
            phase = HeistPhase.ARMING,
            elapsedSec = 0f,
            armingProgress = 0f,
            vaultCrackProgress = 0f,
            alarmCount = 0,
            nearMissCount = 0,
            isNewRecord = false,
            bestTimeDeltaSec = null,
            lastGrade = null,
            hasStolenGift = false,
            waitingForStartPad = false,
            bannerZh = "安保激光充能中… 准备潜入圣诞金库！",
        )
        val centerPos = corridor.toWorld(0f, 1.2f, 0.5f)
        eventQueue.add(HeistEvent.LaserIgnite(centerPos))
        evaluateLasersAt(0f, phase = HeistPhase.ARMING, wallAdjuster = null)
    }

    fun returnToLobby() {
        eventQueue.add(HeistEvent.UiClick)
        vaultCrackSec = 0f
        vaultPinchLatchSec = 0f
        vaultPinchAllowRemote = false
        vaultTick = 0
        beamFlashTimers.fill(0f)
        uiState = uiState.copy(
            phase = HeistPhase.LOBBY,
            elapsedSec = 0f,
            armingProgress = 0f,
            vaultCrackProgress = 0f,
            alarmCount = 0,
            nearMissCount = 0,
            isNewRecord = false,
            bestTimeDeltaSec = null,
            hasStolenGift = false,
            waitingForStartPad = false,
            bannerZh = "第 ${mission.id} 关 · ${mission.titleZh} 就绪，点击「开始潜行」",
        )
        evaluateLasersAt(0f, HeistPhase.LOBBY, wallAdjuster = null)
    }

    fun nextMission() {
        val nextId = if (uiState.missionId >= LevelCatalog.missions.size) 1 else uiState.missionId + 1
        selectMission(nextId)
        if (uiState.phase == HeistPhase.LOBBY) startMission()
    }

    /**
     * Advances simulation by `dt` seconds.
     * Optional `wallAdjuster` clips raw corridor beam endpoints `(start, end)` against scanned real room walls.
     */
    fun step(
        dt: Float,
        body: BodyPoseSample,
        wallAdjuster: ((Int, Vec3, Vec3) -> Pair<Vec3, Vec3>)? = null,
    ): BodyCollisionReport {
        val safeDt = if (dt.isFinite()) dt.coerceIn(0.001f, 0.08f) else 0f

        for (i in beamFlashTimers.indices) {
            if (beamFlashTimers[i] > 0f) {
                beamFlashTimers[i] = (beamFlashTimers[i] - safeDt).coerceAtLeast(0f)
            }
        }
        if (mercyCooldownSec > 0f) {
            mercyCooldownSec = (mercyCooldownSec - safeDt).coerceAtLeast(0f)
        }
        if (proximitySoundCooldownSec > 0f) {
            proximitySoundCooldownSec = (proximitySoundCooldownSec - safeDt).coerceAtLeast(0f)
        }

        val currentPhase = uiState.phase
        when (currentPhase) {
            HeistPhase.LOBBY, HeistPhase.VICTORY -> {
                missionClockSec += safeDt * 0.55
                laserAnimClockSec += safeDt * 0.55
                return simulateLasers(body, laserAnimClockSec.toFloat(), wallAdjuster)
            }

            HeistPhase.ARMING -> {
                // Prevent skipping the Infiltrate phase by aborting/restarting near the Vault:
                // player must be within START_RETURN_RADIUS_M of the Start Pad for lasers to arm!
                val distFromStart = body.headPos.horizontalDistanceTo(corridor.startPadPos)
                if (distFromStart > START_RETURN_RADIUS_M) {
                    armingElapsedSec = 0f
                    uiState = uiState.copy(
                        armingProgress = 0f,
                        waitingForStartPad = true,
                        bannerZh = "🚶 请先走回雪花起点圆盘开局（或退回大厅点「重置朝向」）",
                    )
                    return simulateLasers(body, 0f, wallAdjuster)
                }
                armingElapsedSec += safeDt
                val progress = (armingElapsedSec / ARMING_DURATION_SEC).coerceIn(0f, 1f)
                if (armingElapsedSec >= ARMING_DURATION_SEC - TIME_EPSILON_SEC) {
                    uiState = uiState.copy(
                        phase = HeistPhase.INFILTRATE,
                        armingProgress = 1f,
                        waitingForStartPad = false,
                        bannerZh = "潜入阶段：躲开激光，亲手伸进圣诞金库偷取礼盒！",
                    )
                } else {
                    uiState = uiState.copy(
                        armingProgress = progress,
                        waitingForStartPad = false,
                        bannerZh = "安保激光充能中… 准备潜入圣诞金库！",
                    )
                }
                return simulateLasers(body, 0f, wallAdjuster)
            }

            HeistPhase.INFILTRATE, HeistPhase.ESCAPE_RED_ALERT -> {
                missionClockSec += safeDt
                val missionTimeSec = missionClockSec.toFloat()
                val isEscape = currentPhase == HeistPhase.ESCAPE_RED_ALERT
                // Phase-continuous laser animation clock: only post-unlock delta runs at ESCAPE_SPEED_MULTIPLIER,
                // guaranteeing zero phase jump on Pulse or Sweep lasers at the exact moment Red Alert starts!
                laserAnimClockSec += safeDt * (if (isEscape) ESCAPE_SPEED_MULTIPLIER else 1.0f)
                if (isEscape) {
                    redAlertPulseTimerSec += safeDt
                    if (redAlertPulseTimerSec >= RED_ALERT_PULSE_INTERVAL_SEC) {
                        redAlertPulseTimerSec = 0f
                        eventQueue.add(HeistEvent.RedAlertPulse(corridor.vaultCorePos))
                    }
                }

                val report = simulateLasers(body, laserAnimClockSec.toFloat(), wallAdjuster)
                var alarmCount = uiState.alarmCount
                var banner = uiState.bannerZh
                val tripped = report.tripped
                val alarm = tripped != null && mercyCooldownSec <= 0f
                if (alarm) {
                    mercyCooldownSec = MERCY_INVULNERABLE_SEC
                    alarmCount += 1
                    if (tripped.laserIndex in beamFlashTimers.indices) {
                        beamFlashTimers[tripped.laserIndex] = 1.0f
                    }
                    banner = "⚡ ${tripped.bodyPart.labelZh}触碰激光！警报 +1（累计 $alarmCount 次）"
                    eventQueue.add(
                        HeistEvent.LaserTripped(
                            pos = tripped.beamPoint,
                            laserIndex = tripped.laserIndex,
                            part = tripped.bodyPart,
                            alarmCount = alarmCount,
                        ),
                    )
                } else if (report.closestWarning != null && proximitySoundCooldownSec <= 0f) {
                    val proxRatio = (1f - report.closestWarning.surfaceDistanceM / BodyCollisionSolver.PROXIMITY_RANGE_M)
                        .coerceIn(0f, 1f)
                    if (proxRatio >= 0.42f) {
                        proximitySoundCooldownSec = 0.42f
                        eventQueue.add(HeistEvent.ProximityBuzz(report.closestWarning.beamPoint, proxRatio))
                    }
                }

                val nearMissCount = trackNearMisses(alarm)
                val distFromStartPad = body.headPos.horizontalDistanceTo(corridor.startPadPos)
                if (distFromStartPad > EXTRACTION_PAD_RADIUS_M) {
                    hasExitedStartPadForRun = true
                }
                if (!isEscape) {
                    val vaultCore = corridor.vaultCorePos
                    if (vaultPinchLatchSec > 0f) {
                        vaultPinchLatchSec = (vaultPinchLatchSec - safeDt).coerceAtLeast(0f)
                        if (vaultPinchLatchSec <= 0f) vaultPinchAllowRemote = false
                    }
                    // Enforce true two-way heist: player must physically step outside the Start Pad extraction zone
                    // before cracking the Vault (and pinch reach is capped at 0.82m arm's length on real hardware).
                    val outsideStartZone = distFromStartPad > EXTRACTION_PAD_RADIUS_M
                    val pinchValid = vaultPinchLatchSec > 0f &&
                        (vaultPinchAllowRemote || (outsideStartZone && body.headPos.distanceTo(vaultCore) <= VAULT_PINCH_MAX_DIST_M))
                    val reachedVault = (outsideStartZone && isReachingPoint(body, vaultCore, VAULT_GRAB_RADIUS_M)) || pinchValid
                    if (reachedVault) {
                        if (vaultPinchAllowRemote) hasExitedStartPadForRun = true
                        vaultCrackSec = (vaultCrackSec + safeDt).coerceAtMost(VAULT_CRACK_DURATION_SEC)
                    } else {
                        vaultCrackSec = (vaultCrackSec - safeDt * 0.6f).coerceAtLeast(0f)
                    }
                    val crackProgress = (vaultCrackSec / VAULT_CRACK_DURATION_SEC).coerceIn(0f, 1f)
                    while (vaultTick < 3 && crackProgress >= (vaultTick + 1) * 0.25f) {
                        eventQueue.add(HeistEvent.VaultCrackTick(++vaultTick, vaultCore))
                    }

                    if (crackProgress >= 1f - TIME_EPSILON_SEC) {
                        // Vault cracked! Transition to thrilling Red-Alert Escape!
                        vaultPinchLatchSec = 0f
                        vaultPinchAllowRemote = false
                        redAlertPulseTimerSec = 0f
                        eventQueue.add(HeistEvent.VaultUnlocked(vaultCore))
                        uiState = uiState.copy(
                            phase = HeistPhase.ESCAPE_RED_ALERT,
                            elapsedSec = missionTimeSec,
                            alarmCount = alarmCount,
                            nearMissCount = nearMissCount,
                            vaultCrackProgress = 1f,
                            hasStolenGift = true,
                            bannerZh = "🎁 礼盒到手！全屋红警触发——快带着礼盒冲回起点！",
                        )
                    } else {
                        uiState = uiState.copy(
                            elapsedSec = missionTimeSec,
                            alarmCount = alarmCount,
                            nearMissCount = nearMissCount,
                            vaultCrackProgress = crackProgress,
                            bannerZh = if (reachedVault) {
                                "🔓 正在破解圣诞金库… ${(crackProgress * 100).toInt()}%"
                            } else {
                                banner
                            },
                        )
                    }
                } else {
                    // Escape Phase: return to Start Pad from outside the extraction zone!
                    if (hasExitedStartPadForRun && distFromStartPad <= EXTRACTION_PAD_RADIUS_M) {
                        val grade = computeGrade(alarmCount, missionTimeSec, mission.parTimeSec)
                        val delta = records[mission.id]?.let { missionTimeSec - it.bestTimeSec }
                        updateRecord(mission.id, missionTimeSec, grade, alarmCount == 0, nearMissCount)
                        val victory = HeistEvent.Victory(
                            padPos = corridor.startPadPos + Vec3(0f, 1.15f, 0f),
                            grade = grade,
                            elapsedSec = missionTimeSec,
                            alarms = alarmCount,
                            nearMissCount = nearMissCount,
                        )
                        eventQueue.add(victory)
                        uiState = uiState.copy(
                            phase = HeistPhase.VICTORY,
                            elapsedSec = missionTimeSec,
                            alarmCount = alarmCount,
                            nearMissCount = nearMissCount,
                            isNewRecord = delta == null || delta < 0f,
                            bestTimeDeltaSec = delta,
                            totalZeroTouchMissions = records.values.count { it.zeroTouchCleared },
                            lastGrade = grade,
                            lastClearTimeSec = missionTimeSec,
                            records = exportRecords(),
                            bannerZh = "🏆 潜行大捷！${grade.code} 级「${victory.badgeZh}」· ${formatSec(missionTimeSec)}",
                        )
                    } else {
                        uiState = uiState.copy(
                            elapsedSec = missionTimeSec,
                            alarmCount = alarmCount,
                            nearMissCount = nearMissCount,
                            bannerZh = banner,
                        )
                    }
                }
                return report
            }
        }
    }

    private fun refreshLayout() {
        prevBody = null
        minClearance.fill(Float.POSITIVE_INFINITY)
        rawEndpoints = mission.lasers.map { spec ->
            corridor.toWorld(spec.a.u, spec.a.yM, spec.a.zFrac) to
                corridor.toWorld(spec.b.u, spec.b.yM, spec.b.zFrac)
        }
        var first = 1f
        var last = 0f
        for ((i, spec) in mission.lasers.withIndex()) {
            if (spec.escapeOnly) continue
            val depth = minOf(spec.a.zFrac, spec.b.zFrac)
            ignitionSec[i] = depth
            first = minOf(first, depth)
            last = maxOf(last, depth)
        }
        val span = ARMING_DURATION_SEC - BEAM_EXTEND_SEC
        for (i in mission.lasers.indices) {
            if (mission.lasers[i].escapeOnly) continue
            ignitionSec[i] = if (last > first) span * (ignitionSec[i] - first) / (last - first) else 0f
        }
        if (uiState.phase == HeistPhase.LOBBY) evaluateLasersAt(0f, HeistPhase.LOBBY, wallAdjuster = null)
    }

    private fun trackNearMisses(alarm: Boolean): Int {
        var count = uiState.nearMissCount
        for (slot in evaluatedLasers.indices) {
            val laser = evaluatedLasers[slot]
            val id = laser.index
            val distance = collisions.surfaceDistanceM[slot]
            // Contact invalidates the pass even during mercy or simultaneous hits on several beams.
            if (laser.isLethal && distance <= 0f) lastContactSec[id] = missionClockSec
            if (!laser.isLethal || !distance.isFinite() || distance <= 0f || alarm) {
                minClearance[id] = Float.POSITIVE_INFINITY
            } else if (distance <= NEAR_MISS_ENTER_M + BodyCollisionSolver.DISTANCE_EPS_M && distance < minClearance[id]) {
                minClearance[id] = distance
                closestPass[id] = laser.closestBeamPoint
            } else if (distance >= NEAR_MISS_EXIT_M - BodyCollisionSolver.DISTANCE_EPS_M && minClearance[id].isFinite()) {
                if (missionClockSec - lastContactSec[id] >= CONTACT_GUARD_SEC - TIME_EPSILON_SEC &&
                    missionClockSec - lastNearMissSec[id] >= NEAR_MISS_COOLDOWN_SEC - TIME_EPSILON_SEC
                ) {
                    lastNearMissSec[id] = missionClockSec
                    val cm = (minClearance[id] * 100f).roundToInt().coerceAtLeast(1)
                    eventQueue.add(HeistEvent.NearMiss(closestPass[id], id, cm, ++count))
                }
                minClearance[id] = Float.POSITIVE_INFINITY
            }
        }
        return count
    }

    private fun simulateLasers(
        body: BodyPoseSample,
        tSec: Float,
        wallAdjuster: ((Int, Vec3, Vec3) -> Pair<Vec3, Vec3>)?,
    ): BodyCollisionReport {
        val phase = uiState.phase
        val active = phase == HeistPhase.INFILTRATE || phase == HeistPhase.ESCAPE_RED_ALERT
        collisions.begin(body, corridor.origin.y, if (active) prevBody else null)
        prevBody = if (active) body else null
        evaluateLasersAt(tSec, phase, wallAdjuster, collisions)
        return collisions.report(evaluatedLasers) { evaluatedLasers[it].closestBeamPoint }
    }

    private fun evaluateLasersAt(
        tSec: Float,
        phase: HeistPhase,
        wallAdjuster: ((Int, Vec3, Vec3) -> Pair<Vec3, Vec3>)?,
        solver: BodyCollisionSolver.Buffer? = null,
    ) {
        val isEscape = phase == HeistPhase.ESCAPE_RED_ALERT
        val isLobby = phase == HeistPhase.LOBBY || phase == HeistPhase.VICTORY
        val isArming = phase == HeistPhase.ARMING

        val list = ArrayList<EvaluatedLaser>(mission.lasers.size)
        var visibleCount = 0
        for (index in mission.lasers.indices) {
            val spec = mission.lasers[index]
            if (spec.escapeOnly && !isEscape) continue

            var yOffset = 0f
            var zOffset = 0f
            var intensity = 1f
            var isLethal = !isLobby && !isArming
            var isWarning = isArming

            when (val b = spec.behavior) {
                LaserBehavior.Static -> Unit
                is LaserBehavior.SweepVertical -> {
                    val phaseArg = tSec * b.speedRadPerSec + b.phaseRad
                    yOffset = sin(phaseArg.toDouble()).toFloat() * b.amplitudeM
                }
                is LaserBehavior.SweepHorizontal -> {
                    val phaseArg = tSec * b.speedRadPerSec + b.phaseRad
                    zOffset = sin(phaseArg.toDouble()).toFloat() * b.amplitudeZFrac
                }
                is LaserBehavior.Pulse -> {
                    if (!isLobby && !isArming) {
                        val cycle = b.cycleSec
                        val localT = ((tSec + b.phaseOffsetSec) % cycle + cycle) % cycle
                        when {
                            localT < b.onSec -> {
                                intensity = 1f
                                isLethal = true
                                isWarning = false
                            }
                            localT < b.onSec + b.offSec -> {
                                intensity = 0f
                                isLethal = false
                                isWarning = false
                            }
                            else -> {
                                // Smooth fast telegraph blink before beam re-arms (non-lethal & fair!)
                                val blink = 0.25f + 0.30f * abs(sin((localT * 18.0)).toFloat())
                                intensity = blink
                                isLethal = false
                                isWarning = true
                            }
                        }
                    }
                }
            }

            if (phase == HeistPhase.VICTORY) {
                // Keep the Victory scoreboard 100% clean & unobstructed — no beams slicing across the trophy card!
                intensity = 0f
                isLethal = false
                isWarning = false
            } else if (isLobby) {
                intensity = 0.42f
                isLethal = false
                isWarning = false
            } else if (isArming) {
                intensity = 0.20f + 0.65f * uiState.armingProgress
                isLethal = false
                isWarning = true
            }

            var (rawStart, rawEnd) = rawEndpoints[index]
            if (yOffset != 0f || zOffset != 0f) {
                rawStart = corridor.toWorld(spec.a.u, spec.a.yM + yOffset, spec.a.zFrac + zOffset)
                rawEnd = corridor.toWorld(spec.b.u, spec.b.yM + yOffset, spec.b.zFrac + zOffset)
            }
            val adjusted = wallAdjuster?.invoke(index, rawStart, rawEnd)
            val startW = adjusted?.first ?: rawStart
            val endW = adjusted?.second ?: rawEnd
            val extension = if (isArming) {
                ((armingElapsedSec - ignitionSec[index]) / BEAM_EXTEND_SEC).coerceIn(0f, 1f)
            } else 1f
            val visible = intensity > 0.04f && extension > 0f
            val lethal = isLethal && intensity > 0.5f
            if (visible) visibleCount++
            // Measure against the adjusted endpoints before publishing a single immutable render snapshot.
            val slot = list.size
            solver?.measure(slot, startW, endW, visible, lethal)

            val color = if (isEscape) {
                if (spec.color == LaserColor.GOLD) LaserColor.GOLD else LaserColor.CRIMSON
            } else {
                spec.color
            }

            list.add(
                EvaluatedLaser(
                    index = index,
                    spec = spec,
                    startWorld = startW,
                    endWorld = endW,
                    activeColor = color,
                    intensity = intensity,
                    isLethal = lethal,
                    isWarning = isWarning,
                    isVisible = visible,
                    proximityRatio = solver?.proximity?.get(slot) ?: 0f,
                    closestBeamPoint = startW.lerp(endW, solver?.beamFraction?.get(slot) ?: 0.5f),
                    hitFlash = beamFlashTimers[index],
                    beamExtendFrac = extension,
                ),
            )
        }
        evaluatedLasers = list
        if (visibleCount != uiState.activeLaserCount) uiState = uiState.copy(activeLaserCount = visibleCount)
    }

    private fun isReachingPoint(body: BodyPoseSample, target: Vec3, radiusM: Float): Boolean {
        if (body.headPos.distanceTo(target) <= radiusM + 0.14f) return true
        if (body.leftHandPos != null && body.leftHandPos.isFinite() &&
            body.leftHandPos.distanceTo(body.headPos) <= BodyCollisionSolver.MAX_VALID_HAND_DIST_FROM_HEAD_M &&
            body.leftHandPos.distanceTo(target) <= radiusM
        ) {
            return true
        }
        if (body.rightHandPos != null && body.rightHandPos.isFinite() &&
            body.rightHandPos.distanceTo(body.headPos) <= BodyCollisionSolver.MAX_VALID_HAND_DIST_FROM_HEAD_M &&
            body.rightHandPos.distanceTo(target) <= radiusM
        ) {
            return true
        }
        return false
    }

    private fun computeGrade(alarms: Int, elapsedSec: Float, parSec: Float): HeistGrade {
        return when {
            alarms == 0 && elapsedSec <= parSec * 1.80f -> HeistGrade.S
            alarms <= 2 -> HeistGrade.A
            else -> HeistGrade.B
        }
    }

    private fun updateRecord(missionId: Int, elapsedSec: Float, grade: HeistGrade, zeroTouch: Boolean, nearMisses: Int) {
        val prev = records[missionId]
        records[missionId] = MissionRecord(
            bestTimeSec = minOf(prev?.bestTimeSec ?: elapsedSec, elapsedSec),
            bestGrade = minOf(prev?.bestGrade ?: grade, grade),
            zeroTouchCleared = prev?.zeroTouchCleared == true || zeroTouch,
            bestNearMissCount = maxOf(prev?.bestNearMissCount ?: 0, nearMisses),
        )
    }

    companion object {
        const val ARMING_DURATION_SEC = 0.90f
        private const val TIME_EPSILON_SEC = 1e-6f
        private const val BEAM_EXTEND_SEC = 0.26f
        private const val NEAR_MISS_ENTER_M = 0.11f
        private const val NEAR_MISS_EXIT_M = 0.17f
        private const val CONTACT_GUARD_SEC = 0.6f
        private const val NEAR_MISS_COOLDOWN_SEC = 1.5f
        const val VAULT_CRACK_DURATION_SEC = 0.35f
        const val VAULT_GRAB_RADIUS_M = 0.52f
        const val VAULT_PINCH_MAX_DIST_M = 0.90f
        const val VAULT_PINCH_LATCH_SEC = 0.42f
        const val EXTRACTION_PAD_RADIUS_M = 0.58f
        const val START_RETURN_RADIUS_M = 0.75f
        const val MERCY_INVULNERABLE_SEC = 1.65f
        const val ESCAPE_SPEED_MULTIPLIER = 1.10f
        const val RED_ALERT_PULSE_INTERVAL_SEC = 1.85f

        fun formatSec(sec: Float): String {
            val clamped = sec.coerceAtLeast(0f)
            val tenths = (clamped * 10f).toInt()
            return "${tenths / 10}.${tenths % 10}s"
        }
    }
}
