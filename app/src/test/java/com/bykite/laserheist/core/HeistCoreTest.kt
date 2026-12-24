package com.bykite.laserheist.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeistCoreTest {
    private val start = BodyPoseSample(Vec3(0f, 1.56f, 0f), Vec3.FORWARD)

    private fun armed(mission: Int = 1) = HeistGameController().apply {
        selectMission(mission)
        startMission()
        repeat(18) { step(0.05f, start) }
        assertEquals(HeistPhase.INFILTRATE, uiState.phase)
        drainEvents()
    }

    private fun HeistGameController.atStaticHorizontalBeam(clearance: Float, x: Float = 0f): BodyPoseSample {
        val beam = evaluatedLasers.first {
            it.spec.behavior == LaserBehavior.Static &&
                kotlin.math.abs(it.spec.a.u) >= 0.99f &&
                kotlin.math.abs(it.spec.b.u) >= 0.99f
        }
        val dz = BodyCollisionSolver.HEAD_RADIUS_M + BodyCollisionSolver.LASER_BEAM_RADIUS_M + clearance
        return start.copy(headPos = Vec3(x, beam.startWorld.y, beam.startWorld.z + dz))
    }

    private fun HeistGameController.finish() {
        val reach = start.copy(headPos = corridor.vaultCorePos + Vec3.UP * 0.25f)
        repeat(10) { step(0.05f, reach) }
        assertEquals(HeistPhase.ESCAPE_RED_ALERT, uiState.phase)
        step(0.05f, start)
        assertEquals(HeistPhase.VICTORY, uiState.phase)
    }

    private fun beam(y: Float, z: Float = 0f) = EvaluatedLaser(
        index = 7,
        spec = LaserSpec(CorridorPoint(-1f, y, 0.5f), CorridorPoint(1f, y, 0.5f), LaserColor.CRIMSON),
        startWorld = Vec3(-1f, y, z),
        endWorld = Vec3(1f, y, z),
        activeColor = LaserColor.CRIMSON,
        intensity = 1f,
        isLethal = true,
        isWarning = false,
        isVisible = true,
        proximityRatio = 0f,
        closestBeamPoint = Vec3(0f, y, z),
        hitFlash = 0f,
    )

    @Test
    fun segmentClosestPointAndPairMathAreExact() {
        val res = SpatialGeometry.closestPointOnSegment(
            point = Vec3(0f, 1.5f, 0f),
            segA = Vec3(-1f, 1.0f, 0f),
            segB = Vec3(1f, 1.0f, 0f),
        )
        assertEquals(0.5f, res.distance, 1e-4f)
        assertEquals(0.5f, res.t, 1e-4f)

        // Skew perpendicular segments separated by 0.4m along Z
        val pair = SpatialGeometry.closestPointsBetweenSegments(
            p1 = Vec3(-1f, 1.0f, 0f),
            q1 = Vec3(1f, 1.0f, 0f),
            p2 = Vec3(0f, 0.5f, 0.4f),
            q2 = Vec3(0f, 1.5f, 0.4f),
        )
        assertEquals(0.4f, pair.distance, 1e-4f)
    }

    @Test
    fun allFiveMissionsRespectSafeStartAndVaultZonesAndPoolCap() {
        fun isAnchoredOnRoomBoundary(p: CorridorPoint): Boolean {
            return kotlin.math.abs(p.u) >= 0.99f ||
                p.yM <= LevelCatalog.FLOOR_ANCHOR_Y_M + 0.03f ||
                p.yM >= CorridorFrame.CEILING_ANCHOR_MIN_M
        }
        for (mission in LevelCatalog.missions) {
            assertTrue("Mission ${mission.id} exceeds pool cap", mission.lasers.size <= LevelCatalog.MAX_POOL_LASERS)
            assertTrue("Mission ${mission.id} should have >= 6 lasers", mission.lasers.size >= 6)
            for (laser in mission.lasers) {
                assertTrue("Start pad zone must stay clear in mission ${mission.id}", laser.a.zFrac >= 0.28f && laser.b.zFrac >= 0.28f)
                assertTrue("Vault grab zone must stay clear in mission ${mission.id}", laser.a.zFrac <= 0.86f && laser.b.zFrac <= 0.86f)
                assertTrue(
                    "No mid-air floating turrets in mission ${mission.id}: ${laser.a} -> ${laser.b}",
                    isAnchoredOnRoomBoundary(laser.a) && isAnchoredOnRoomBoundary(laser.b),
                )
            }
            // Enforce generous longitudinal gate spacing so players can stand up & stride between gates!
            val gateDepths = mission.lasers
                .filter { it.a.yM < CorridorFrame.CEILING_ANCHOR_MIN_M || it.b.yM < CorridorFrame.CEILING_ANCHOR_MIN_M }
                .map { ((it.a.zFrac + it.b.zFrac) * 0.5f * 100f).toInt() / 100f }
                .distinct()
                .sorted()
            val minExpectedSpacing = if (mission.id <= 4) 0.24f else 0.18f
            for (i in 1 until gateDepths.size) {
                val gap = gateDepths[i] - gateDepths[i - 1]
                assertTrue(
                    "Mission ${mission.id} gate gap $gap too tight between ${gateDepths[i - 1]} and ${gateDepths[i]}",
                    gap >= minExpectedSpacing - 1e-4f,
                )
            }
        }
    }

    @Test
    fun missionsCannotBeCheesedByStraightCenterCrouch() {
        val dt = 1f / 90f
        for (mission in LevelCatalog.missions) {
            val ctrl = HeistGameController()
            ctrl.selectMission(mission.id)
            ctrl.selectPreset(CorridorPreset.STANDARD, Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
            ctrl.startMission()
            repeat(81) { ctrl.step(dt, start) }
            val endZ = ctrl.corridor.lengthM - 0.32f
            for (i in 1..200) {
                val z = -endZ * (i / 200f)
                ctrl.step(dt, BodyPoseSample(Vec3(0f, 0.92f, z), Vec3.FORWARD))
            }
            assertTrue(
                "Mission ${mission.id} must NOT allow straight u=0 crouch-cheese without triggering a partition gate!",
                ctrl.uiState.alarmCount > 0,
            )
        }
    }

    @Test
    fun invalidZeroHandCoordinateIsSafelyIgnoredByCollisionSolver() {
        val laser = EvaluatedLaser(
            index = 0,
            spec = LaserSpec(CorridorPoint(-1f, 0f, 0.5f), CorridorPoint(1f, 0f, 0.5f), LaserColor.CRIMSON),
            startWorld = Vec3(-1f, 0f, 0f),
            endWorld = Vec3(1f, 0f, 0f),
            activeColor = LaserColor.CRIMSON,
            intensity = 1f,
            isLethal = true,
            isWarning = false,
            isVisible = true,
            proximityRatio = 0f,
            closestBeamPoint = Vec3.ZERO,
            hitFlash = 0f,
        )
        val report = BodyCollisionSolver.evaluate(
            body = BodyPoseSample(
                headPos = Vec3(0f, 1.65f, -2.0f),
                headForward = Vec3.FORWARD,
                leftHandPos = Vec3.ZERO, // uninitialized tracking glitch!
                rightHandPos = Vec3(99f, 99f, 99f), // out-of-range tracking glitch!
            ),
            lasers = listOf(laser),
        )
        assertNull("Glitch hand coords must never trip lasers", report.tripped)
    }

    @Test
    fun rightHandReachingThroughBeamTripsRightHandAlarm() {
        val laser = EvaluatedLaser(
            index = 2,
            spec = LaserSpec(CorridorPoint(-1f, 1.2f, 0.5f), CorridorPoint(1f, 1.2f, 0.5f), LaserColor.CRIMSON),
            startWorld = Vec3(-1.2f, 1.2f, -1.0f),
            endWorld = Vec3(1.2f, 1.2f, -1.0f),
            activeColor = LaserColor.CRIMSON,
            intensity = 1f,
            isLethal = true,
            isWarning = false,
            isVisible = true,
            proximityRatio = 0f,
            closestBeamPoint = Vec3.ZERO,
            hitFlash = 0f,
        )
        val report = BodyCollisionSolver.evaluate(
            body = BodyPoseSample(
                headPos = Vec3(0f, 1.60f, -0.45f),
                headForward = Vec3.FORWARD,
                rightWristPos = Vec3(0.10f, 1.20f, -0.70f),
                rightHandPos = Vec3(0.10f, 1.20f, -1.05f),
            ),
            lasers = listOf(laser),
        )
        assertNotNull(report.tripped)
        assertEquals(BodyPart.RIGHT_HAND, report.tripped!!.bodyPart)
        assertEquals(2, report.tripped!!.laserIndex)
    }

    @Test
    fun fullTwoPhaseHeistLoopProducesZeroTouchSRank() {
        val ctrl = HeistGameController()
        ctrl.recenterCorridor(Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
        ctrl.selectMission(1)
        ctrl.startMission()
        assertEquals(HeistPhase.ARMING, ctrl.uiState.phase)

        // Advance past arming while safely on Start Pad
        val startStand = BodyPoseSample(headPos = Vec3(0f, 1.56f, 0f), headForward = Vec3.FORWARD)
        repeat(20) { ctrl.step(0.05f, startStand) }
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)
        assertEquals(0, ctrl.uiState.alarmCount)

        // Move cleanly through Gate 3's open left lane to Vault and reach hand into Vault core to crack it
        val vaultCore = ctrl.corridor.vaultCorePos
        val atVault = BodyPoseSample(
            headPos = vaultCore + Vec3(-0.35f, 0.25f, 0.35f),
            headForward = Vec3.FORWARD,
            rightWristPos = vaultCore + Vec3(-0.15f, 0f, 0.22f),
            rightHandPos = vaultCore,
        )
        repeat(15) { ctrl.step(0.05f, atVault) }
        assertEquals(HeistPhase.ESCAPE_RED_ALERT, ctrl.uiState.phase)
        assertTrue(ctrl.uiState.hasStolenGift)

        // Return to Start Pad cleanly
        ctrl.step(0.05f, startStand)
        assertEquals(HeistPhase.VICTORY, ctrl.uiState.phase)
        assertEquals(HeistGrade.S, ctrl.uiState.lastGrade)
        assertEquals(0, ctrl.uiState.alarmCount)
        assertTrue(ctrl.uiState.records[1]!!.zeroTouchCleared)

        // Next frame in VICTORY must hide all corridor lasers so Trophy Scoreboard stays 100% unobstructed!
        ctrl.step(0.05f, startStand)
        assertTrue("Victory phase must hide corridor beams", ctrl.evaluatedLasers.none { it.isVisible })
    }

    @Test
    fun mercyCooldownPreventsAlarmSpamOnSingleTouch() {
        val ctrl = HeistGameController()
        ctrl.recenterCorridor(Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
        ctrl.selectMission(1)
        ctrl.startMission()

        val startStand = BodyPoseSample(Vec3(0f, 1.56f, 0f), Vec3.FORWARD)
        repeat(20) { ctrl.step(0.05f, startStand) }
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)

        // Stand directly inside beam #0 for 1.0s (20 frames)
        val beam0 = ctrl.evaluatedLasers.first()
        val beamMid = (beam0.startWorld + beam0.endWorld) * 0.5f
        val touchingPose = BodyPoseSample(headPos = beamMid, headForward = Vec3.FORWARD)
        repeat(20) { ctrl.step(0.05f, touchingPose) }

        assertEquals("1.65s mercy cooldown must count only 1 alarm during 1.0s touch", 1, ctrl.uiState.alarmCount)
    }

    @Test
    fun pulseLaserProvidesSafeOffWindowAndSafeWarningTelegraph() {
        val ctrl = HeistGameController()
        ctrl.recenterCorridor(Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
        ctrl.selectMission(3) // Pulse mission
        ctrl.startMission()

        val startStand = BodyPoseSample(Vec3(0f, 1.56f, 0f), Vec3.FORWARD)
        repeat(20) { ctrl.step(0.05f, startStand) }
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)

        // Advance into OFF window (onSec=1.30 -> t=1.60s is OFF)
        repeat(32) { ctrl.step(0.05f, startStand) }
        val pulseBeamOff = ctrl.evaluatedLasers.first()
        assertFalse("Pulse beam should be non-lethal during OFF window", pulseBeamOff.isLethal)
        assertFalse("Pulse beam should be invisible during OFF window", pulseBeamOff.isVisible)

        // Advance into WARN telegraph window (on+off=3.35 -> t=3.55s is WARN, visible but still non-lethal!)
        repeat(39) { ctrl.step(0.05f, startStand) }
        val pulseBeamWarn = ctrl.evaluatedLasers.first()
        assertFalse("Warning telegraph must stay non-lethal for fairness", pulseBeamWarn.isLethal)
        assertTrue("Warning telegraph must be visibly flashing", pulseBeamWarn.isWarning && pulseBeamWarn.isVisible)
    }

    @Test
    fun corridorPresetsScaleCleanlyAcrossCompactToChallenge() {
        val ctrl = HeistGameController()
        ctrl.selectPreset(CorridorPreset.COMPACT, Vec3(0f, 1.6f, 0f), Vec3.FORWARD, floorY = 0f)
        assertEquals(CorridorPreset.COMPACT.lengthM, ctrl.corridor.lengthM, 1e-4f)
        ctrl.selectPreset(CorridorPreset.CHALLENGE, Vec3(0f, 1.6f, 0f), Vec3.FORWARD, floorY = 0f)
        assertEquals(CorridorPreset.CHALLENGE.lengthM, ctrl.corridor.lengthM, 1e-4f)
    }

    @Test
    fun eyeCalibrationScalesOnlyHighBeamsAndRespectsFloorAndCeiling() {
        val floor = -0.65f
        fun frame(eye: Float) = CorridorFrame.fromHeadPose(
            Vec3(1f, floor + eye, 2f), Vec3.RIGHT, floor, 3f, 2f,
        )
        val short = frame(1.12f)
        val tall = frame(1.92f)
        assertEquals(floor + 0.15f, frame(2.25f).origin.y, 1e-5f)
        assertEquals(1.32f, short.standingEyeHeightM, 1e-5f)
        assertEquals(1.88f, tall.standingEyeHeightM, 1e-5f)
        assertEquals(0.86f, short.heightScale, 1e-5f)
        assertEquals(1.16f, tall.heightScale, 1e-5f)
        for (frame in listOf(short, frame(1.45f), frame(1.78f), tall)) {
            for (y in listOf(0.04f, 0.34f, 0.55f)) {
                assertEquals(floor + y, frame.toWorld(0f, y, 0.4f).y, 1e-5f)
            }
            val high = frame.toWorld(0.5f, 1.24f, 0.4f)
            assertEquals(floor + 1.24f * frame.heightScale, high.y, 1e-5f)
            assertEquals(2.2f, high.x, 1e-5f)
            assertEquals(2.5f, high.z, 1e-5f)
            assertEquals(floor + CorridorFrame.VAULT_CORE_HEIGHT_M, frame.vaultCorePos.y, 1e-5f)
        }
        assertEquals(floor + 0.50f, short.toWorld(0f, 0.56f, 0f).y, 1e-5f)
        assertEquals(floor + tall.ceilingM - 0.08f, tall.toWorld(0f, 2.3f, 1f).y, 1e-5f)
    }

    @Test
    fun missingOrInvalidFloorFallsBackToNominalEyeHeight() {
        for (floor in listOf(null, Float.NaN, Float.NEGATIVE_INFINITY)) {
            val frame = CorridorFrame.fromHeadPose(Vec3(0f, 2.22f, 0f), Vec3.UP, floor, 3f, 2f)
            assertEquals(1f, frame.heightScale, 1e-5f)
            assertEquals(0.66f, frame.origin.y, 1e-5f)
            assertEquals(Vec3.FORWARD, frame.forward)
        }
    }

    @Test
    fun crouchedTorsoClearsAnkleBeamButRealTorsoAndHandContactsStillTrip() {
        for (floor in listOf(-1.3f, 0f, 1.8f)) {
            val ankle = listOf(beam(floor + 0.34f))
            for (eye in listOf(0.72f, 0.88f, 1f, 1.14f)) {
                val crouch = start.copy(headPos = Vec3(0f, floor + eye, 0f))
                val safe = BodyCollisionSolver.evaluate(crouch, ankle, floor)
                assertNull(safe.tripped)
                assertTrue(safe.closestWarning!!.surfaceDistanceM > 0f)
                val torso = BodyCollisionSolver.evaluate(crouch, listOf(beam(floor + 0.55f)), floor)
                assertEquals(BodyPart.TORSO, torso.tripped?.bodyPart)
                val hand = crouch.copy(leftHandPos = Vec3(0.2f, floor + 0.34f, 0f))
                assertEquals(BodyPart.LEFT_HAND, BodyCollisionSolver.evaluate(hand, ankle, floor).tripped?.bodyPart)
            }
        }
    }

    @Test
    fun controllerUsesRecenteredFloorForCrouchedPlayer() {
        val ctrl = HeistGameController()
        ctrl.recenterCorridor(Vec3(0f, 3.56f, 0f), Vec3.FORWARD, 2f)
        ctrl.startMission()
        repeat(18) { ctrl.step(0.05f, start.copy(headPos = Vec3(0f, 3.56f, 0f))) }
        val gate2Bar = ctrl.evaluatedLasers[3] // Gate 2 horizontal bar at y = floor + 1.34m = 3.34m
        val gentleBow = start.copy(headPos = Vec3(0f, 3.12f, gate2Bar.startWorld.z))
        assertNull(ctrl.step(0.01f, gentleBow).tripped)
        assertEquals(0, ctrl.uiState.alarmCount)
    }

    @Test
    fun sweepCatchesBothHandsGrazingAtThreeMetersPerSecondAt90Hz() {
        val lasers = listOf(beam(1.2f))
        for (part in listOf(BodyPart.LEFT_HAND, BodyPart.RIGHT_HAND)) {
            fun pose(z: Float): BodyPoseSample {
                val hand = Vec3(0.2f, 1.236f, z)
                val body = start.copy(headPos = Vec3(0f, 1.56f, 0.5f))
                return if (part == BodyPart.LEFT_HAND) body.copy(leftHandPos = hand) else body.copy(rightHandPos = hand)
            }
            val prev = pose(-1f / 60f)
            val now = pose(1f / 60f)
            assertNull(BodyCollisionSolver.evaluate(prev, lasers).tripped)
            assertNull(BodyCollisionSolver.evaluate(now, lasers).tripped)
            val hit = BodyCollisionSolver.evaluate(now, lasers, prevBody = prev).tripped!!
            assertEquals(part, hit.bodyPart)
            assertEquals(7, hit.laserIndex)
            assertEquals(-0.002f, hit.surfaceDistanceM, 1e-5f)
            assertEquals(0.2f, hit.beamPoint.x, 1e-5f)
        }
    }

    @Test
    fun sweepRejectsTrackingJumpsJitterAndInvalidPreviousSamples() {
        val lasers = listOf(beam(1.2f))
        fun pose(z: Float) = start.copy(headPos = Vec3(0f, 1.56f, 0.5f), rightHandPos = Vec3(0f, 1.2f, z))
        fun trip(old: BodyPoseSample, z: Float) = BodyCollisionSolver.evaluate(pose(z), lasers, prevBody = old).tripped
        assertNotNull(trip(pose(-0.225f), 0.225f))
        assertNull(trip(pose(-0.226f), 0.225f))
        assertNull(trip(pose(0.035f), 0.044f))
        assertNotNull(trip(pose(0.035f), 0.046f))
        assertNull(trip(pose(-0.1f).copy(rightWristPos = Vec3(Float.NaN, 0f, 0f)), 0.1f))
        assertNull(trip(pose(-0.1f).copy(headPos = Vec3(0f, 1.56f, 3f)), 0.1f))
        assertNotNull(trip(pose(-0.6f), 0f))
    }

    @Test
    fun controllerSweepsConsecutiveSamplesAndDropsHistoryOnRecenter() {
        val ctrl = armed()
        val beam0 = ctrl.evaluatedLasers.first()
        val center = (beam0.startWorld + beam0.endWorld) * 0.5f
        val safeHead = Vec3(0.55f, center.y, center.z + 0.35f)
        val before = BodyPoseSample(safeHead, Vec3.FORWARD, leftHandPos = center + Vec3.FORWARD * 0.12f)
        val after = BodyPoseSample(safeHead, Vec3.FORWARD, leftHandPos = center - Vec3.FORWARD * 0.12f)
        assertNull(ctrl.step(0.01f, before).tripped)
        ctrl.recenterCorridor(start.headPos, Vec3.FORWARD, 0f)
        assertNull(ctrl.step(0.01f, after).tripped)
        assertEquals(BodyPart.LEFT_HAND, ctrl.step(0.01f, before).tripped?.bodyPart)
        assertEquals(1, ctrl.uiState.alarmCount)
    }

    @Test
    fun segmentDistanceHandlesPointsParallelAndClampedEndpoints() {
        val p = Vec3(0f, 1f, 0f)
        val q = Vec3(1f, 1f, 0f)
        val far = Vec3(2f, 1f, 0f)
        assertEquals(2f, SpatialGeometry.closestPointsBetweenSegments(p, p, far, far).distance, 1e-6f)
        val end = SpatialGeometry.closestPointsBetweenSegments(p, q, far, far)
        assertEquals(q, end.pointOnA)
        assertEquals(1f, end.distance, 1e-6f)
        val parallel = SpatialGeometry.closestPointsBetweenSegments(p, far, q + Vec3.UP, far + Vec3.UP)
        assertEquals(1f, parallel.distance, 1e-6f)
        assertEquals(q, parallel.pointOnA)
    }

    @Test
    fun nearMissRequiresEntryThenExitAndKeepsTightestPoint() {
        val ctrl = armed()
        val staticBeam = ctrl.evaluatedLasers.first {
            it.spec.behavior == LaserBehavior.Static &&
                kotlin.math.abs(it.spec.a.u) >= 0.99f &&
                kotlin.math.abs(it.spec.b.u) >= 0.99f
        }
        ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.111f))
        ctrl.step(0.05f, start)
        assertEquals(0, ctrl.uiState.nearMissCount)
        ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.11f))
        ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.04f, x = 0.32f))
        ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.169f))
        assertEquals(0, ctrl.uiState.nearMissCount)
        ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.17f))
        assertEquals(1, ctrl.uiState.nearMissCount)
        val event = ctrl.drainEvents().filterIsInstance<HeistEvent.NearMiss>().single()
        assertEquals(staticBeam.index, event.laserIndex)
        assertEquals(4, event.clearanceCm)
        assertEquals(1, event.comboCount)
        assertEquals(0.32f, event.pos.x, 1e-5f)
        assertEquals(staticBeam.startWorld.z, event.pos.z, 1e-5f)
    }

    @Test
    fun translatedWorldOriginsKeepContactAndBothNearMissThresholdsInclusive() {
        for (z in listOf(0f, 0.5f, 4f, -1f)) {
            val ctrl = armed()
            ctrl.recenterCorridor(Vec3(0f, 1.56f, z), Vec3.FORWARD, 0f)
            ctrl.step(0.05f, start.copy(headPos = Vec3(0f, 1.56f, z)))
            ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.11f))
            ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.17f))
            assertEquals(1, ctrl.uiState.nearMissCount)
            assertEquals(0f, ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0f)).tripped!!.surfaceDistanceM, 1e-6f)
            assertEquals(1, ctrl.uiState.alarmCount)
        }
    }

    @Test
    fun nearMissCooldownIsPerLaserAndDoesNotQueueSuppressedPasses() {
        val ctrl = armed()
        val near = ctrl.atStaticHorizontalBeam(0.06f)
        val staticBeam = ctrl.evaluatedLasers.first {
            it.spec.behavior == LaserBehavior.Static &&
                kotlin.math.abs(it.spec.a.u) >= 0.99f &&
                kotlin.math.abs(it.spec.b.u) >= 0.99f
        }
        ctrl.step(0.05f, near)
        ctrl.step(0.05f, start)
        val pair = staticBeam.startWorld to staticBeam.endWorld
        // Put a second emitter on the same line through the real-wall callback.
        ctrl.step(0.05f, near) { i, a, b -> if (i == 0) pair else a to b }
        ctrl.step(0.05f, start)
        assertEquals(2, ctrl.uiState.nearMissCount)
        repeat(25) { ctrl.step(0.05f, start) }
        ctrl.step(0.05f, near)
        ctrl.step(0.05f, start) // 1.45s since the first pass
        assertEquals(2, ctrl.uiState.nearMissCount)
        repeat(2) { ctrl.step(0.05f, start) }
        assertEquals(2, ctrl.uiState.nearMissCount)
        ctrl.step(0.05f, near)
        ctrl.step(0.05f, start)
        val events = ctrl.drainEvents().filterIsInstance<HeistEvent.NearMiss>()
        assertEquals(listOf(staticBeam.index, 0, staticBeam.index), events.map { it.laserIndex })
        assertEquals(listOf(1, 2, 3), events.map { it.comboCount })
    }

    @Test
    fun alarmCancelsThePassAndBlocksReentryForSixTenths() {
        val ctrl = armed()
        val near = ctrl.atStaticHorizontalBeam(0.05f)
        ctrl.step(0.05f, near)
        ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(-0.02f))
        ctrl.step(0.05f, start)
        repeat(8) { ctrl.step(0.05f, start) }
        ctrl.step(0.05f, near)
        ctrl.step(0.05f, start)
        assertEquals(1, ctrl.uiState.alarmCount)
        assertEquals(0, ctrl.uiState.nearMissCount)
        ctrl.step(0.05f, near)
        ctrl.step(0.05f, start)
        assertEquals(1, ctrl.uiState.nearMissCount)
        assertEquals(1, ctrl.drainEvents().filterIsInstance<HeistEvent.NearMiss>().size)
    }

    @Test
    fun cooldownsExpireOnTheExactFrameEvenAfterThirtySecondsAt90Hz() {
        val dt = 1f / 90f
        for (guard in listOf(false, true)) {
            val ctrl = armed()
            repeat(2700) { ctrl.step(dt, start) }
            val near = ctrl.atStaticHorizontalBeam(0.11f)
            if (guard) {
                ctrl.step(dt, ctrl.atStaticHorizontalBeam(-0.01f))
            } else {
                ctrl.step(dt, near)
                ctrl.step(dt, start)
                assertEquals(1, ctrl.uiState.nearMissCount)
            }
            val frames = if (guard) 54 else 135
            repeat(frames - 2) { ctrl.step(dt, start) }
            ctrl.step(dt, near)
            ctrl.step(dt, ctrl.atStaticHorizontalBeam(0.17f))
            assertEquals(if (guard) 1 else 2, ctrl.uiState.nearMissCount)
            assertEquals((2700 + frames + if (guard) 1 else 2) / 90f, ctrl.uiState.elapsedSec, 1e-5f)
        }
    }

    @Test
    fun pulseGoingDarkDoesNotAwardAnEscapeOrCarryItToTheNextCycle() {
        val ctrl2 = armed(3) // on=1.30, off=2.05, warn=0.65 (cycle=4.00)
        repeat(24) { ctrl2.step(0.05f, start) } // t = 1.20s (ON)
        val pulse0 = ctrl2.evaluatedLasers.first()
        val dz = BodyCollisionSolver.HEAD_RADIUS_M + BodyCollisionSolver.LASER_BEAM_RADIUS_M + 0.05f
        val nearPulse = start.copy(headPos = Vec3(0f, pulse0.startWorld.y, pulse0.startWorld.z + dz))
        ctrl2.step(0.05f, nearPulse) // t = 1.25s (ON)
        assertTrue(ctrl2.evaluatedLasers.first().isLethal)
        ctrl2.step(0.08f, start) // t = 1.33s (OFF!)
        assertFalse(ctrl2.evaluatedLasers.first().isVisible)
        repeat(55) { ctrl2.step(0.05f, start) } // t = 4.08s (next cycle ON)
        assertTrue(ctrl2.evaluatedLasers.first().isLethal)
        assertTrue(ctrl2.drainEvents().filterIsInstance<HeistEvent.NearMiss>().none { it.laserIndex == 0 })
    }

    @Test
    fun armingExtendsFromFrontToBackWithTiedRowsAndFullWallEndpoints() {
        val ctrl = HeistGameController()
        assertTrue(ctrl.evaluatedLasers.all { it.beamExtendFrac == 1f })
        ctrl.startMission()
        assertTrue(ctrl.evaluatedLasers.all { it.beamExtendFrac == 0f && !it.isLethal })
        val farWall = ctrl.evaluatedLasers.first().endWorld
        repeat(2) { ctrl.step(0.065f, start) }
        assertEquals(0.5f, ctrl.evaluatedLasers.first().beamExtendFrac, 1e-5f)
        assertEquals(farWall, ctrl.evaluatedLasers.first().endWorld)
        assertEquals(0f, ctrl.evaluatedLasers.last().beamExtendFrac, 0f)
        repeat(2) { ctrl.step(0.065f, start) }
        assertEquals(1f, ctrl.evaluatedLasers.first().beamExtendFrac, 1e-5f)
        repeat(6) { ctrl.step(0.075f, start) }
        ctrl.step(0.06f, start)
        assertEquals(HeistPhase.ARMING, ctrl.uiState.phase)
        for (laser in ctrl.evaluatedLasers.takeLast(2)) {
            assertEquals(0.5f, laser.beamExtendFrac, 1e-5f)
            assertFalse(laser.isLethal)
        }
        repeat(2) { ctrl.step(0.065f, start) }
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)
        assertTrue(ctrl.evaluatedLasers.all { it.beamExtendFrac == 1f && it.isLethal })
    }

    @Test
    fun allMissionsArmByDepthEvenWhenCatalogOrderDiffers() {
        for (mission in LevelCatalog.missions) {
            val ctrl = HeistGameController()
            ctrl.selectMission(mission.id)
            ctrl.startMission()
            val prev = FloatArray(mission.lasers.size)
            repeat(80) {
                ctrl.step(1f / 90f, start)
                assertEquals(HeistPhase.ARMING, ctrl.uiState.phase)
                val rows = ctrl.evaluatedLasers.sortedBy { minOf(it.spec.a.zFrac, it.spec.b.zFrac) }
                var preceding = 1f
                for (laser in rows) {
                    assertTrue(laser.beamExtendFrac in prev[laser.index]..preceding)
                    assertFalse(laser.isLethal || laser.spec.escapeOnly)
                    prev[laser.index] = laser.beamExtendFrac
                    preceding = laser.beamExtendFrac
                }
                assertEquals(rows.count { it.isVisible }, ctrl.uiState.activeLaserCount)
            }
            ctrl.step(1f / 90f, start)
            assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)
            assertTrue(ctrl.evaluatedLasers.all { it.beamExtendFrac == 1f })
        }
    }

    @Test
    fun vaultRatchetTicksExactlyOncePerQuarterDespiteProgressDecay() {
        val ctrl = armed()
        val target = ctrl.corridor.vaultCorePos
        val reach = start.copy(headPos = target + Vec3.UP * 0.25f, rightHandPos = target)
        fun ticks() = ctrl.drainEvents().filterIsInstance<HeistEvent.VaultCrackTick>()
        val eighth = HeistGameController.VAULT_CRACK_DURATION_SEC / 8f
        ctrl.step(eighth, reach)
        assertTrue(ticks().isEmpty())
        ctrl.step(eighth, reach)
        assertEquals(listOf(HeistEvent.VaultCrackTick(1, target)), ticks())
        repeat(2) { ctrl.step(eighth, reach) }
        assertEquals(listOf(HeistEvent.VaultCrackTick(2, target)), ticks())
        repeat(8) { ctrl.step(eighth * 2f, start) }
        assertEquals(0f, ctrl.uiState.vaultCrackProgress, 0f)
        repeat(5) { ctrl.step(eighth, reach) }
        assertTrue(ticks().isEmpty())
        ctrl.step(eighth, reach)
        assertEquals(listOf(HeistEvent.VaultCrackTick(3, target)), ticks())
        repeat(2) { ctrl.step(eighth, reach) }
        assertEquals(listOf(HeistEvent.VaultUnlocked(target)), ctrl.drainEvents())
    }

    @Test
    fun victoryHighlightsTwoCleanPassesWithoutChangingGradeOrLeakingToNextRun() {
        val ctrl = armed()
        repeat(2) {
            ctrl.step(0.05f, ctrl.atStaticHorizontalBeam(0.08f))
            ctrl.step(0.05f, start)
            repeat(30) { ctrl.step(0.05f, start) }
        }
        ctrl.finish()
        val victory = ctrl.drainEvents().filterIsInstance<HeistEvent.Victory>().single()
        assertEquals(HeistGrade.S, victory.grade)
        assertEquals(2, victory.nearMissCount)
        assertEquals("极影零触碰", victory.badgeZh)
        assertEquals(HeistGrade.S.badgeZh, victory.copy(alarms = 1).badgeZh)
        assertEquals(HeistGrade.S.badgeZh, victory.copy(nearMissCount = 1).badgeZh)
        assertTrue(ctrl.uiState.bannerZh.contains(victory.badgeZh))
        assertEquals(2, ctrl.exportRecords().getValue(1).bestNearMissCount)
        assertTrue(ctrl.uiState.isNewRecord)
        assertNull(ctrl.uiState.bestTimeDeltaSec)
        ctrl.nextMission()
        assertEquals(0, ctrl.uiState.nearMissCount)
        assertFalse(ctrl.uiState.isNewRecord)
        assertEquals(1, ctrl.uiState.totalZeroTouchMissions)
        assertEquals(1, ctrl.drainEvents().filterIsInstance<HeistEvent.LaserIgnite>().size)
    }

    @Test
    fun restoreIsSilentAndFiltersCorruptOrUnknownRecordsWithoutAliasing() {
        val ctrl = HeistGameController()
        ctrl.recenterCorridor(Vec3(2f, 1.74f, 3f), Vec3.RIGHT, 0f)
        val valid = MissionRecord(11.25f, HeistGrade.S, true, 4)
        val saved = mutableMapOf(
            1 to valid,
            2 to valid.copy(bestTimeSec = Float.NaN),
            3 to valid.copy(bestTimeSec = -1f),
            4 to valid.copy(bestNearMissCount = -1),
            5 to MissionRecord(25f, HeistGrade.B, false),
            99 to valid,
        )
        ctrl.importRecords(saved)
        saved.clear()
        val snapshot = ctrl.exportRecords()
        assertEquals(setOf(1, 5), snapshot.keys)
        assertEquals(valid, snapshot[1])
        assertEquals(snapshot, ctrl.uiState.records)
        assertEquals(1, ctrl.uiState.totalZeroTouchMissions)
        ctrl.importRecords(emptyMap())
        assertEquals(2, snapshot.size)
        assertEquals(0, ctrl.uiState.totalZeroTouchMissions)
        ctrl.setInitialPreset(CorridorPreset.COMPACT)
        assertEquals(CorridorPreset.COMPACT, ctrl.uiState.preset)
        assertEquals(CorridorPreset.COMPACT.widthM, ctrl.corridor.widthM, 0f)
        assertEquals(Vec3(2f, 0f, 3f), ctrl.corridor.origin)
        assertEquals(1.74f, ctrl.corridor.standingEyeHeightM, 1e-5f)
        assertEquals(2f + 0.28f * CorridorPreset.COMPACT.lengthM, ctrl.evaluatedLasers.first().startWorld.x, 1e-5f)
        assertTrue(ctrl.drainEvents().isEmpty())
    }

    @Test
    fun fasterTieAndSlowerClearsUsePriorTimeAndPreserveIndependentBests() {
        val ctrl = armed()
        ctrl.importRecords(mapOf(1 to MissionRecord(10f, HeistGrade.B, false, 5), 3 to MissionRecord(15f, HeistGrade.S, true)))
        ctrl.finish()
        val best = ctrl.uiState.lastClearTimeSec
        ctrl.drainEvents()
        assertTrue(ctrl.uiState.isNewRecord)
        assertEquals(best - 10f, ctrl.uiState.bestTimeDeltaSec!!, 1e-5f)
        assertEquals(MissionRecord(best, HeistGrade.S, true, 5), ctrl.exportRecords()[1])
        val saved = ctrl.exportRecords()
        for (extra in listOf(0, 5)) {
            ctrl.startMission()
            assertNull(ctrl.uiState.bestTimeDeltaSec)
            repeat(18 + extra) { ctrl.step(0.05f, start) }
            ctrl.finish()
            assertFalse(ctrl.uiState.isNewRecord)
            assertEquals(0.05f * extra, ctrl.uiState.bestTimeDeltaSec!!, 1e-5f)
            assertEquals(2, ctrl.uiState.totalZeroTouchMissions)
            assertEquals(saved, ctrl.exportRecords())
            val ticks = ctrl.drainEvents().filterIsInstance<HeistEvent.VaultCrackTick>()
            assertEquals(listOf(1, 2, 3), ticks.map { it.step })
        }
    }

    @Test
    fun reusableBufferResetsHiddenBeamsAndSeparatesSlotsFromLaserIds() {
        val laser = beam(1.56f)
        val buffer = BodyCollisionSolver.Buffer(2)
        val beams = listOf(beam(1.56f, 0.2f).copy(index = 12), laser)
        BodyCollisionSolver.evaluateInto(start, beams, buffer)
        assertEquals(1, buffer.trippedSlot)
        assertEquals(0, buffer.warningSlot)
        assertEquals(0.122f, buffer.surfaceDistanceM[0], 1e-5f)
        assertEquals(0.5f, buffer.beamFraction[1], 1e-5f)
        assertEquals(7, BodyCollisionSolver.evaluate(start, beams).tripped?.laserIndex)
        val safe = listOf(laser.copy(isVisible = false), laser.copy(isLethal = false, isWarning = true))
        BodyCollisionSolver.evaluateInto(start, safe, buffer)
        assertEquals(-1, buffer.trippedSlot)
        assertEquals(-1, buffer.warningSlot)
        assertTrue(buffer.proximity.all { it == 0f })
        assertTrue(buffer.surfaceDistanceM[0].isInfinite())
    }

    @Test
    fun ninetyHertzSteadyStateAgreesWithReusableSolverAndRetainsSnapshots() {
        val ctrl = armed(5)
        val first = ctrl.step(1f / 90f, start)
        val savedPoints = first.perLaserClosestPoint.copyOf()
        val buffer = BodyCollisionSolver.Buffer()
        val pillar = ctrl.evaluatedLasers.first()
        fun hands(dz: Float) = start.copy(
            leftHandPos = Vec3(pillar.startWorld.x + 0.04f, 1.15f, pillar.startWorld.z + dz),
            rightHandPos = Vec3(pillar.startWorld.x + 0.14f, 1.15f, pillar.startWorld.z + dz),
        )
        val near = hands(0.08f)
        val far = hands(0.24f)
        var prev = start
        repeat(2700) { frame ->
            val body = if (frame % 2 == 0) near else far
            val report = ctrl.step(1f / 90f, body)
            val lasers = ctrl.evaluatedLasers
            BodyCollisionSolver.evaluateInto(body, lasers, buffer, prevBody = prev)
            assertEquals(0, report.closestWarning?.laserIndex)
            assertTrue(buffer.proximity[0] > 0.75f)
            assertEquals(lasers.size, report.perLaserProximity.size)
            for (i in lasers.indices) {
                assertEquals(buffer.proximity[i], report.perLaserProximity[i], 1e-6f)
                assertEquals(lasers[i].closestBeamPoint, report.perLaserClosestPoint[i])
                assertTrue(lasers[i].closestBeamPoint.isFinite())
                assertTrue(lasers[i].proximityRatio in 0f..1f)
            }
            prev = body
        }
        assertEquals(0, ctrl.uiState.alarmCount)
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)
        assertTrue(savedPoints.contentEquals(first.perLaserClosestPoint))
    }

    @Test
    fun forwardWallClearanceClampsVaultSafelyInFrontOfRealWall() {
        val frame = CorridorFrame.fromHeadPose(
            headPos = Vec3(0f, 1.56f, 0f),
            headForward = Vec3.FORWARD,
            floorY = 0f,
            lengthM = CorridorPreset.STANDARD.lengthM,
            widthM = CorridorPreset.STANDARD.widthM,
            maxForwardClearanceM = 2.20f,
        )
        assertEquals(2.20f - CorridorFrame.WALL_VAULT_BUFFER_M, frame.lengthM, 1e-5f)
        assertFalse(frame.isForwardWallTight)

        for (wallDist in listOf(1.20f, 1.60f, 1.82f)) {
            val tight = CorridorFrame.fromHeadPose(
                headPos = Vec3(0f, 1.56f, 0f),
                headForward = Vec3.FORWARD,
                floorY = 0f,
                lengthM = CorridorPreset.STANDARD.lengthM,
                widthM = CorridorPreset.STANDARD.widthM,
                maxForwardClearanceM = wallDist,
            )
            assertEquals(CorridorFrame.MIN_CORRIDOR_LENGTH_M, tight.lengthM, 1e-5f)
            assertTrue("Wall at ${wallDist}m must be flagged tight (< 1.83m)", tight.isForwardWallTight)
        }
    }

    @Test
    fun tightFrontWallBlocksMissionLaunchUntilUserReorients() {
        for (wallDist in listOf(1.20f, 1.60f)) {
            val ctrl = HeistGameController()
            ctrl.recenterCorridor(Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f, maxForwardClearanceM = wallDist)
            ctrl.startMission()
            assertEquals("Wall at ${wallDist}m must stay safely in LOBBY", HeistPhase.LOBBY, ctrl.uiState.phase)
            assertTrue(ctrl.uiState.bannerZh.contains("1.83m"))
        }

        // Turning toward an open 2.00m wall clears the stale alert banner and unlocks normal mission start cleanly
        val openCtrl = HeistGameController()
        openCtrl.recenterCorridor(Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f, maxForwardClearanceM = 1.20f)
        assertTrue(openCtrl.corridor.isForwardWallTight)
        assertTrue(openCtrl.uiState.bannerZh.contains("⚠️"))
        openCtrl.recenterCorridor(Vec3(2.4f, 0.0f, -1.3f), Vec3(1f, 0f, 0f), floorY = -1.56f, maxForwardClearanceM = 2.00f)
        assertFalse(openCtrl.corridor.isForwardWallTight)
        assertFalse(openCtrl.uiState.bannerZh.contains("⚠️"))
        assertEquals(2.4f, openCtrl.corridor.origin.x, 1e-5f)
        assertEquals(-1.56f, openCtrl.corridor.origin.y, 1e-5f)
        assertEquals(-1.3f, openCtrl.corridor.origin.z, 1e-5f)
        openCtrl.startMission()
        assertEquals(HeistPhase.ARMING, openCtrl.uiState.phase)
    }

    @Test
    fun shortCorridorBlocksStandingPinchCrackAndInstantExtractionFromStartZone() {
        // Reproduces the 2.00m wall (1.62m corridor) & 0.50m step scenario: standing inside the 0.58m Start Pad
        // can NEVER pinch-crack the Vault or instant-extract without physically traversing the corridor!
        val ctrl = HeistGameController()
        ctrl.selectPreset(CorridorPreset.COMPACT, Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f, maxForwardClearanceM = 2.00f)
        ctrl.startMission()
        repeat(18) { ctrl.step(0.05f, start) }
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)

        val insideStartZone = BodyPoseSample(Vec3(0f, 1.56f, -0.50f), Vec3.FORWARD)
        ctrl.requestVaultPinchLatch(allowRemote = false)
        repeat(15) { ctrl.step(0.05f, insideStartZone) }
        assertEquals("Pinching from inside the 0.58m extraction pad must NOT unlock Vault", HeistPhase.INFILTRATE, ctrl.uiState.phase)
        assertEquals(0f, ctrl.uiState.vaultCrackProgress, 0f)
    }

    @Test
    fun continuousRoundTripWalkthroughClearsMissionOneCompactAndStandardWithZeroAlarms() {
        // Real multi-action spy walk: stand upright & side-step RIGHT around Gate 1 (z=0.28)
        // -> gentle bow under Gate 2 (y=1.34m, z=0.57) -> stand upright & side-step LEFT around Gate 3 (z=0.86)
        // -> crack Vault -> wait for Gate 2 Red-Alert pulse OFF window -> return to Start Pad for 0-alarm S-Rank!
        val dt = 1f / 90f
        for (preset in CorridorPreset.entries) {
            val ctrl = HeistGameController()
            ctrl.selectMission(1)
            ctrl.selectPreset(preset, Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
            ctrl.startMission()
            repeat(81) { ctrl.step(dt, start) }
            assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)

            val halfW = ctrl.corridor.widthM * 0.5f
            val rightLaneX = halfW * 0.55f
            val leftLaneX = -halfW * 0.55f
            val len = ctrl.corridor.lengthM

            fun walk(from: Vec3, to: Vec3, frames: Int, fwd: Vec3 = Vec3.FORWARD) {
                for (i in 1..frames) {
                    if (ctrl.uiState.phase == HeistPhase.VICTORY) return
                    val t = i.toFloat() / frames
                    ctrl.step(dt, BodyPoseSample(from.lerp(to, t), fwd))
                }
            }

            // Waypoints with comfortable standing height (1.56m) and only a light bow (1.12m) at Gate 2!
            val pStart = Vec3(0f, 1.56f, 0f)
            val pGate1Approach = Vec3(rightLaneX, 1.56f, -len * 0.14f)
            val pGate1Clear = Vec3(rightLaneX, 1.56f, -len * 0.42f)
            val pGate2Bow = Vec3(0f, 1.12f, -len * 0.57f)
            val pGate3Approach = Vec3(leftLaneX, 1.56f, -len * 0.72f)
            val pVaultFront = Vec3(leftLaneX * 0.5f, 1.56f, -(len - 0.34f))

            walk(pStart, pGate1Approach, 30)
            walk(pGate1Approach, pGate1Clear, 45)
            walk(pGate1Clear, pGate2Bow, 45)
            walk(pGate2Bow, pGate3Approach, 45)
            walk(pGate3Approach, pVaultFront, 45)

            val crackPose = BodyPoseSample(
                headPos = pVaultFront,
                headForward = Vec3.FORWARD,
                rightWristPos = ctrl.corridor.vaultCorePos + Vec3(0f, 0f, 0.20f),
                rightHandPos = ctrl.corridor.vaultCorePos,
            )
            repeat(40) { ctrl.step(dt, crackPose) }
            assertEquals("Continuous walk must reach Red-Alert Escape ($preset)", HeistPhase.ESCAPE_RED_ALERT, ctrl.uiState.phase)
            assertEquals("Outbound multi-action walk must trigger 0 alarms ($preset)", 0, ctrl.uiState.alarmCount)

            // Return through Gate 3 left lane, wait for Gate 2 Red-Alert pulse OFF window, bow under Gate 2, right lane past Gate 1!
            walk(pVaultFront, pGate3Approach, 45, Vec3(0f, 0f, 1f))
            var guardFrames = 0
            while (guardFrames < 400) {
                val pulse = ctrl.evaluatedLasers.first { it.spec.escapeOnly }
                if (!pulse.isLethal && !pulse.isWarning) break
                ctrl.step(dt, BodyPoseSample(pGate3Approach, Vec3(0f, 0f, 1f)))
                guardFrames++
            }
            walk(pGate3Approach, pGate2Bow, 35, Vec3(0f, 0f, 1f))
            walk(pGate2Bow, pGate1Clear, 35, Vec3(0f, 0f, 1f))
            walk(pGate1Clear, pGate1Approach, 45, Vec3(0f, 0f, 1f))
            walk(pGate1Approach, pStart, 30, Vec3(0f, 0f, 1f))

            assertEquals("Continuous round-trip must finish in VICTORY ($preset)", HeistPhase.VICTORY, ctrl.uiState.phase)
            assertEquals("Continuous round-trip must achieve 0 alarms ($preset)", 0, ctrl.uiState.alarmCount)
            assertEquals(HeistGrade.S, ctrl.uiState.lastGrade)
        }
    }

    @Test
    fun restartingNearVaultHoldsArmingUntilPlayerReturnsToStartPad() {
        val ctrl = HeistGameController()
        ctrl.recenterCorridor(Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
        ctrl.startMission()
        val atVault = BodyPoseSample(ctrl.corridor.vaultCorePos + Vec3(0f, 0.25f, 0.20f), Vec3.FORWARD)
        repeat(25) { ctrl.step(0.05f, atVault) }
        assertEquals(HeistPhase.ARMING, ctrl.uiState.phase)
        assertTrue(ctrl.uiState.waitingForStartPad)
        assertEquals(0f, ctrl.uiState.armingProgress, 0f)

        // Stepping back onto the Start Pad allows normal arming to proceed cleanly.
        repeat(18) { ctrl.step(0.05f, start) }
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)
        assertFalse(ctrl.uiState.waitingForStartPad)
    }

    @Test
    fun pinchLatchCracksVaultOrganicallyOverRealRenderedFrames() {
        val ctrl = armed(1)
        val nearby = BodyPoseSample(ctrl.corridor.vaultCorePos + Vec3(0f, 0.20f, 0.65f), Vec3.FORWARD)
        ctrl.requestVaultPinchLatch()
        // After 1 frame (0.05s), crack progress must be ~14.3%, NOT instantly unlocked!
        ctrl.step(0.05f, nearby)
        assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)
        assertEquals(0.05f / HeistGameController.VAULT_CRACK_DURATION_SEC, ctrl.uiState.vaultCrackProgress, 1e-4f)
        repeat(6) { ctrl.step(0.05f, nearby) }
        assertEquals(HeistPhase.ESCAPE_RED_ALERT, ctrl.uiState.phase)
        assertTrue(ctrl.uiState.hasStolenGift)
    }

    @Test
    fun redAlertTransitionPreservesPulseLaserPhaseContinuityWithoutInstantAmbush() {
        val ctrl = armed(3)
        // Mission 3 X-gate beams #5 and #6 have on=1.30, off=2.05, warn=0.65, offset=1.70 -> at t=4.50s, localT=2.20s (OFF!)
        repeat(90) { ctrl.step(0.05f, start) }
        val pulseBefore = ctrl.evaluatedLasers.first { it.index == 5 }
        assertFalse("Beam #5 must be safely OFF before unlock", pulseBefore.isLethal)

        val ctrlExact = armed(3)
        repeat(83) { ctrlExact.step(0.05f, start) } // t = 4.15s
        val reach = start.copy(headPos = ctrlExact.corridor.vaultCorePos + Vec3.UP * 0.25f)
        repeat(7) { ctrlExact.step(0.05f, reach) } // t = 4.50s -> unlocks!
        assertEquals(HeistPhase.ESCAPE_RED_ALERT, ctrlExact.uiState.phase)
        // Next single 90 Hz frame after Red Alert must remain OFF (phase-continuous, no jump into ON!)
        ctrlExact.step(1f / 90f, reach)
        for (idx in listOf(5, 6)) {
            val pulseAfter = ctrlExact.evaluatedLasers.first { it.index == idx }
            assertFalse("Red Alert must not jump Pulse #$idx into instant lethal ON!", pulseAfter.isLethal)
            assertFalse("Pulse #$idx should remain invisible while inside continuous OFF window", pulseAfter.isVisible)
        }
    }

    @Test
    fun allFiveMissionsAcrossAllThreePresetsPreserveWalkableClearanceChannel() {
        for (preset in CorridorPreset.entries) {
            for (mission in LevelCatalog.missions) {
                val ctrl = HeistGameController()
                ctrl.selectMission(mission.id)
                ctrl.selectPreset(preset, Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
                ctrl.startMission()
                repeat(18) { ctrl.step(0.05f, start) }
                assertEquals(HeistPhase.INFILTRATE, ctrl.uiState.phase)

                // Probe 12 depth slices across the corridor; at every slice, at least one human posture
                // (standing / crouched / side-stepped) at some phase within a 3.5s timing window must be safe!
                val heights = floatArrayOf(0.84f, 1.05f, 1.32f, 1.56f)
                val lateralUs = floatArrayOf(-0.55f, 0f, 0.55f)
                for (stepIdx in 1..11) {
                    val zFrac = stepIdx / 12f
                    var slicePassable = false
                    for (tStep in 0..14) {
                        val sim = HeistGameController()
                        sim.selectMission(mission.id)
                        sim.selectPreset(preset, Vec3(0f, 1.56f, 0f), Vec3.FORWARD, floorY = 0f)
                        sim.startMission()
                        repeat(18) { sim.step(0.05f, start) }
                        repeat(tStep * 5) { sim.step(0.05f, start) }
                        for (u in lateralUs) {
                            for (h in heights) {
                                val pos = sim.corridor.toWorld(u, h, zFrac)
                                val report = BodyCollisionSolver.evaluate(
                                    body = BodyPoseSample(headPos = pos, headForward = Vec3.FORWARD),
                                    lasers = sim.evaluatedLasers,
                                    floorY = sim.corridor.origin.y,
                                )
                                if (report.tripped == null) {
                                    slicePassable = true
                                    break
                                }
                            }
                            if (slicePassable) break
                        }
                        if (slicePassable) break
                    }
                    assertTrue(
                        "Mission ${mission.id} (${preset.name}) slice zFrac=$zFrac must remain human-passable!",
                        slicePassable,
                    )
                }
            }
        }
    }

    @Test
    fun rejectsOutOfRangeFloorPlaneAndFallsBackToNaturalEyeHeight() {
        val head = Vec3(0f, 1.65f, -0.26f)
        val rogueFloor = CorridorFrame.fromHeadPose(
            headPos = head,
            headForward = Vec3.FORWARD,
            floorY = -1.50f,
            lengthM = 2.85f,
            widthM = 2.40f,
        )
        assertEquals(head.y - CorridorFrame.DEFAULT_EYE_TO_FLOOR_M, rogueFloor.origin.y, 1e-4f)
        assertEquals(CorridorFrame.DEFAULT_EYE_TO_FLOOR_M, rogueFloor.standingEyeHeightM, 1e-4f)

        val validFloor = CorridorFrame.fromHeadPose(
            headPos = head,
            headForward = Vec3.FORWARD,
            floorY = 0.12f,
            lengthM = 2.85f,
            widthM = 2.40f,
        )
        assertEquals(0.12f, validFloor.origin.y, 1e-4f)
        assertEquals(1.53f, validFloor.standingEyeHeightM, 1e-4f)
    }
}
