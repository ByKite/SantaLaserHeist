package com.bykite.laserheist.core

data class BodyPoseSample(
    val headPos: Vec3,
    val headForward: Vec3,
    val leftHandPos: Vec3? = null,
    val leftWristPos: Vec3? = null,
    val rightHandPos: Vec3? = null,
    val rightWristPos: Vec3? = null,
)

data class LaserProximityHit(
    val laserIndex: Int,
    val bodyPart: BodyPart,
    val beamPoint: Vec3,
    val surfaceDistanceM: Float,
)

data class BodyCollisionReport(
    val tripped: LaserProximityHit?,
    val closestWarning: LaserProximityHit?,
    val perLaserProximity: FloatArray,
    val perLaserClosestPoint: Array<Vec3>,
)

/**
 * High-precision upper-body + dual-hand spatial laser collision solver:
 *  - Forgiving visual-core head sphere (`r = 0.072m`) & torso capsule (`r = 0.082m`) so blind-spot
 *    shoulders/occiput never trigger unfair phantom trips while side-stepping or ducking.
 *  - Left & right bare-hand/forearm capsules (`wrist -> palm/index`, `r = 0.032m`, guarded against
 *    invalid `(0,0,0)` or out-of-range tracking glitches `> 1.25m` from head!)
 *  - Smooth continuous proximity field (`0.0` beyond `0.30m`, `1.0` at contact) driving live
 *    warning rings sliding along each laser beam + spatial high-voltage buzz!
 */
object BodyCollisionSolver {
    const val HEAD_RADIUS_M = 0.072f
    const val TORSO_RADIUS_M = 0.082f
    const val TORSO_TOP_DROP_M = 0.24f
    const val TORSO_BOTTOM_DROP_M = 0.62f
    const val HAND_RADIUS_M = 0.032f
    const val LASER_BEAM_RADIUS_M = 0.006f
    const val PROXIMITY_RANGE_M = 0.30f
    const val MAX_VALID_HAND_DIST_FROM_HEAD_M = 1.25f
    // Subtracting translated world coordinates can move exact contact by a few float ULPs.
    internal const val DISTANCE_EPS_M = 1e-6f

    fun evaluate(
        body: BodyPoseSample,
        lasers: List<EvaluatedLaser>,
        floorY: Float = 0f,
        prevBody: BodyPoseSample? = null,
    ): BodyCollisionReport {
        val out = Buffer(lasers.size)
        evaluateInto(body, lasers, out, floorY, prevBody)
        return out.report(lasers) { i ->
            val laser = lasers[i]
            laser.startWorld.lerp(laser.endWorld, out.beamFraction[i])
        }
    }

    /** No per-frame allocations. Use one buffer per simulation; slots follow list order, not laser IDs. */
    fun evaluateInto(
        body: BodyPoseSample,
        lasers: List<EvaluatedLaser>,
        out: Buffer,
        floorY: Float = 0f,
        prevBody: BodyPoseSample? = null,
    ) {
        require(lasers.size <= out.surfaceDistanceM.size)
        out.begin(body, floorY, prevBody)
        for (i in lasers.indices) {
            val laser = lasers[i]
            out.measure(i, laser.startWorld, laser.endWorld, laser.isVisible, laser.isLethal)
        }
    }

    class Buffer(capacity: Int = LevelCatalog.MAX_POOL_LASERS) {
        val surfaceDistanceM = FloatArray(capacity)
        val beamFraction = FloatArray(capacity)
        val closestPart = Array(capacity) { BodyPart.HEAD }
        val proximity = FloatArray(capacity)
        var trippedSlot = -1
            private set
        var warningSlot = -1
            private set

        private var head = Vec3.ZERO
        private var torsoTopY = 0f
        private var torsoBottomY = 0f
        private var left: Vec3? = null
        private var right: Vec3? = null
        private var leftWrist: Vec3? = null
        private var rightWrist: Vec3? = null
        private var leftSweep: Vec3? = null
        private var rightSweep: Vec3? = null

        internal fun begin(body: BodyPoseSample, floorY: Float, prev: BodyPoseSample?) {
            trippedSlot = -1
            warningSlot = -1
            head = body.headPos
            torsoTopY = head.y - TORSO_TOP_DROP_M
            torsoBottomY = head.y - TORSO_BOTTOM_DROP_M
            if (head.y - floorY < 1.15f) {
                // Protect the capsule surface, not just its axis, even for a deep crouch.
                val minCenterY = floorY + 0.42f + TORSO_RADIUS_M
                torsoTopY = maxOf(torsoTopY, minCenterY + 0.12f)
                torsoBottomY = maxOf(torsoBottomY, minCenterY).coerceAtMost(torsoTopY - 0.12f)
            }
            leftWrist = body.leftWristPos
            rightWrist = body.rightWristPos
            left = body.leftHandPos?.takeIf { isValidHand(head, it, leftWrist) }
            right = body.rightHandPos?.takeIf { isValidHand(head, it, rightWrist) }
            leftSweep = sweepStart(left, prev, prev?.leftHandPos, prev?.leftWristPos)
            rightSweep = sweepStart(right, prev, prev?.rightHandPos, prev?.rightWristPos)
        }

        private fun sweepStart(hand: Vec3?, prev: BodyPoseSample?, old: Vec3?, wrist: Vec3?): Vec3? {
            if (hand == null || prev == null || old == null || !isValidHand(prev.headPos, old, wrist)) return null
            val travel = hand.distanceTo(old)
            return if (travel > 0.01f && travel <= 0.45f) old else null
        }

        internal fun measure(i: Int, a: Vec3, b: Vec3, visible: Boolean, lethal: Boolean) {
            surfaceDistanceM[i] = Float.POSITIVE_INFINITY
            beamFraction[i] = 0.5f
            closestPart[i] = BodyPart.HEAD
            proximity[i] = 0f
            if (!visible) return

            test(i, a, b, head, head, BodyPart.HEAD, HEAD_RADIUS_M)
            test(i, a, b, head, head, BodyPart.TORSO, TORSO_RADIUS_M, torsoTopY, torsoBottomY)
            left?.let { hand ->
                test(i, a, b, leftWrist ?: hand, hand, BodyPart.LEFT_HAND, HAND_RADIUS_M)
                leftSweep?.let { test(i, a, b, it, hand, BodyPart.LEFT_HAND, HAND_RADIUS_M) }
            }
            right?.let { hand ->
                test(i, a, b, rightWrist ?: hand, hand, BodyPart.RIGHT_HAND, HAND_RADIUS_M)
                rightSweep?.let { test(i, a, b, it, hand, BodyPart.RIGHT_HAND, HAND_RADIUS_M) }
            }
            if (!lethal) return

            if (kotlin.math.abs(surfaceDistanceM[i]) <= DISTANCE_EPS_M) surfaceDistanceM[i] = 0f
            val distance = surfaceDistanceM[i]
            proximity[i] = (1f - distance / PROXIMITY_RANGE_M).coerceIn(0f, 1f)
            if (distance <= 0f) {
                if (trippedSlot < 0 || distance < surfaceDistanceM[trippedSlot]) trippedSlot = i
            } else if (distance <= PROXIMITY_RANGE_M) {
                if (warningSlot < 0 || distance < surfaceDistanceM[warningSlot]) warningSlot = i
            }
        }

        private fun test(
            i: Int, a: Vec3, b: Vec3, from: Vec3, to: Vec3, part: BodyPart, radius: Float,
            fromY: Float = from.y, toY: Float = to.y,
        ) {
            SpatialGeometry.segmentDistance(from, to, a, b, fromY, toY) { _, t, distance ->
                val surface = distance - (radius + LASER_BEAM_RADIUS_M)
                if (surface < surfaceDistanceM[i]) {
                    surfaceDistanceM[i] = surface
                    closestPart[i] = part
                    beamFraction[i] = t
                }
            }
        }

        // The legacy return value owns its arrays; a later step must not mutate a retained report.
        internal inline fun report(lasers: List<EvaluatedLaser>, point: (Int) -> Vec3): BodyCollisionReport {
            val points = Array(lasers.size) { point(it) }
            return BodyCollisionReport(
                hit(trippedSlot, lasers, points),
                hit(warningSlot, lasers, points),
                proximity.copyOf(lasers.size),
                points,
            )
        }

        internal fun hit(i: Int, lasers: List<EvaluatedLaser>, points: Array<Vec3>): LaserProximityHit? =
            if (i < 0) null else LaserProximityHit(lasers[i].index, closestPart[i], points[i], surfaceDistanceM[i])
    }

    private fun isValidHand(headPos: Vec3, hand: Vec3, wrist: Vec3?): Boolean {
        if (!headPos.isFinite() || !hand.isFinite()) return false
        if (hand.lengthSquared() < 1e-4f) return false
        if (hand.distanceTo(headPos) > MAX_VALID_HAND_DIST_FROM_HEAD_M) return false
        if (wrist != null && (!wrist.isFinite() || wrist.distanceTo(headPos) > MAX_VALID_HAND_DIST_FROM_HEAD_M)) {
            return false
        }
        return true
    }
}
