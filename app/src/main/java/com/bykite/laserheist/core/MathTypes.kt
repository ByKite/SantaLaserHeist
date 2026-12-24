package com.bykite.laserheist.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )

    fun lengthSquared(): Float = x * x + y * y + z * z
    fun length(): Float = sqrt(lengthSquared())
    fun horizontalDistanceTo(o: Vec3): Float = hypot(x - o.x, z - o.z)
    fun distanceTo(o: Vec3): Float {
        val dx = x - o.x
        val dy = y - o.y
        val dz = z - o.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun normalized(): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else FORWARD
    }

    fun lerp(target: Vec3, t: Float): Vec3 {
        val c = t.coerceIn(0f, 1f)
        return Vec3(
            x + (target.x - x) * c,
            y + (target.y - y) * c,
            z + (target.z - z) * c,
        )
    }

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val FORWARD = Vec3(0f, 0f, -1f)
        val RIGHT = Vec3(1f, 0f, 0f)
    }
}

data class Ray3(val origin: Vec3, val direction: Vec3)

/**
 * Room-anchored heist corridor coordinate frame:
 *  - `origin`: floor center of the Start / Extraction Pad.
 *  - `forward`: horizontal unit vector pointing from Start Pad toward Santa's Vault.
 *  - `right`: horizontal unit vector perpendicular to `forward` (`forward x UP`).
 *  - Normalized corridor coordinates `(u, yM, zFrac)`:
 *      - `u` in `[-1f, +1f]`: lateral span (`-1` = left wall, `+1` = right wall)
 *      - `yM`: nominal height; low hurdles keep their physical height above `origin.y`.
 *      - `zFrac` in `[0f, 1f]`: longitudinal progress (`0` = Start Pad, `1` = Vault)
 */
data class CorridorFrame(
    val origin: Vec3,
    val forward: Vec3,
    val right: Vec3,
    val lengthM: Float,
    val widthM: Float,
    val ceilingM: Float = 2.45f,
    val standingEyeHeightM: Float = DEFAULT_EYE_TO_FLOOR_M,
    val isForwardWallTight: Boolean = false,
) {
    val heightScale: Float = (standingEyeHeightM / DEFAULT_EYE_TO_FLOOR_M).coerceIn(0.86f, 1.16f)
    val startPadPos: Vec3 get() = origin
    val vaultFloorPos: Vec3 = origin + forward * lengthM
    val vaultCorePos: Vec3 = vaultFloorPos + Vec3(0f, VAULT_CORE_HEIGHT_M, 0f)
    val yawRad: Float get() = atan2(forward.x, forward.z)

    fun toWorld(u: Float, yM: Float, zFrac: Float): Vec3 {
        val lateral = u * widthM * 0.5f
        val height = when {
            yM >= CEILING_ANCHOR_MIN_M -> ceilingM - 0.08f
            yM > 0.55f -> (yM * heightScale).coerceIn(0.50f, ceilingM - 0.08f)
            else -> yM.coerceIn(0f, ceilingM - 0.08f)
        }
        val depth = zFrac.coerceIn(0f, 1f) * lengthM
        return Vec3(
            origin.x + right.x * lateral + forward.x * depth,
            origin.y + height,
            origin.z + right.z * lateral + forward.z * depth,
        )
    }

    companion object {
        const val VAULT_CORE_HEIGHT_M = 1.24f
        const val DEFAULT_EYE_TO_FLOOR_M = 1.56f
        const val CEILING_ANCHOR_MIN_M = 2.24f
        const val MIN_CORRIDOR_LENGTH_M = 1.45f
        const val WALL_VAULT_BUFFER_M = 0.38f
        const val MIN_SAFE_WALL_CLEARANCE_M = MIN_CORRIDOR_LENGTH_M + WALL_VAULT_BUFFER_M

        fun fromHeadPose(
            headPos: Vec3,
            headForward: Vec3,
            floorY: Float?,
            lengthM: Float,
            widthM: Float,
            maxForwardClearanceM: Float? = null,
        ): CorridorFrame {
            val fLen = hypot(headForward.x, headForward.z)
            val fwd = if (fLen > 1e-4f) {
                Vec3(headForward.x / fLen, 0f, headForward.z / fLen)
            } else {
                Vec3.FORWARD
            }
            // Right-handed Y-up: right = forward x UP
            val right = Vec3(-fwd.z, 0f, fwd.x).normalized()
            // Reject blatantly impossible/uncalibrated planes (e.g. > 2.50m below eye or above head)
            // so a downstairs floor or emulator offset never sinks the Christmas Vault into the floor;
            // still preserve graceful clamping for moderately tall room offsets up to 2.50m.
            val plausibleFloorY = floorY?.takeIf { it.isFinite() && (headPos.y - it) in 0.40f..2.50f }
            val resolvedFloorY = plausibleFloorY ?: (headPos.y - DEFAULT_EYE_TO_FLOOR_M)
            val safeFloorY = resolvedFloorY.coerceIn(headPos.y - 2.1f, headPos.y - 0.85f)
            val validClearance = maxForwardClearanceM?.takeIf { it.isFinite() && it > 0.4f }
            val clampedLength = if (validClearance != null) {
                minOf(lengthM, validClearance - WALL_VAULT_BUFFER_M).coerceIn(MIN_CORRIDOR_LENGTH_M, 4.4f)
            } else {
                lengthM.coerceIn(1.8f, 4.4f)
            }
            val tightWall = validClearance != null && validClearance < MIN_SAFE_WALL_CLEARANCE_M
            return CorridorFrame(
                origin = Vec3(headPos.x, safeFloorY, headPos.z),
                forward = fwd,
                right = right,
                lengthM = clampedLength,
                widthM = widthM.coerceIn(1.5f, 3.6f),
                standingEyeHeightM = (headPos.y - safeFloorY).coerceIn(1.32f, 1.88f),
                isForwardWallTight = tightWall,
            )
        }
    }
}

data class ClosestPointResult(
    val closestOnSegment: Vec3,
    val t: Float,
    val distance: Float,
)

data class SegmentPairResult(
    val pointOnA: Vec3,
    val pointOnB: Vec3,
    val distance: Float,
)

object SpatialGeometry {
    /** Exact closest point on finite 3D segment [segA, segB] to `point`. */
    fun closestPointOnSegment(point: Vec3, segA: Vec3, segB: Vec3): ClosestPointResult {
        val ab = segB - segA
        val lenSq = ab.lengthSquared()
        if (lenSq < 1e-10f) {
            return ClosestPointResult(segA, 0f, point.distanceTo(segA))
        }
        val t = ((point - segA).dot(ab) / lenSq).coerceIn(0f, 1f)
        val closest = segA + ab * t
        return ClosestPointResult(closest, t, point.distanceTo(closest))
    }

    /**
     * Exact closest points and Euclidean distance between two finite 3D line segments
     * `[p1, q1]` and `[p2, q2]` (Christer Ericson, Real-Time Collision Detection §5.1.9).
     */
    fun closestPointsBetweenSegments(
        p1: Vec3,
        q1: Vec3,
        p2: Vec3,
        q2: Vec3,
    ): SegmentPairResult = segmentDistance(p1, q1, p2, q2) { s, t, distance ->
        SegmentPairResult(p1.lerp(q1, s), p2.lerp(q2, t), distance)
    }

    // The collision loop needs only the beam fraction and distance. Y overrides avoid temporary torso vectors.
    internal inline fun <T> segmentDistance(
        p1: Vec3, q1: Vec3, p2: Vec3, q2: Vec3,
        startY: Float = p1.y, endY: Float = q1.y,
        result: (Float, Float, Float) -> T,
    ): T {
        val ux = q1.x - p1.x
        val uy = endY - startY
        val uz = q1.z - p1.z
        val vx = q2.x - p2.x
        val vy = q2.y - p2.y
        val vz = q2.z - p2.z
        val rx = p1.x - p2.x
        val ry = startY - p2.y
        val rz = p1.z - p2.z
        val a = ux * ux + uy * uy + uz * uz
        val e = vx * vx + vy * vy + vz * vz
        val f = vx * rx + vy * ry + vz * rz

        var s: Float
        var t: Float

        if (a <= 1e-8f) {
            s = 0f
            t = if (e <= 1e-8f) 0f else (f / e).coerceIn(0f, 1f)
        } else {
            val c = ux * rx + uy * ry + uz * rz
            if (e <= 1e-8f) {
                t = 0f
                s = (-c / a).coerceIn(0f, 1f)
            } else {
                val b = ux * vx + uy * vy + uz * vz
                val denom = a * e - b * b
                s = if (denom > 1e-7f * a * e) {
                    ((b * f - c * e) / denom).coerceIn(0f, 1f)
                } else {
                    0f
                }
                t = (b * s + f) / e
                if (t < 0f) {
                    t = 0f
                    s = (-c / a).coerceIn(0f, 1f)
                } else if (t > 1f) {
                    t = 1f
                    s = ((b - c) / a).coerceIn(0f, 1f)
                }
            }
        }
        val dx = rx + ux * s - vx * t
        val dy = ry + uy * s - vy * t
        val dz = rz + uz * s - vz * t
        return result(s, t, sqrt(dx * dx + dy * dy + dz * dz))
    }

    fun wrapAngleRad(rad: Float): Float {
        var r = rad
        val twoPi = (2.0 * PI).toFloat()
        while (r > PI) r -= twoPi
        while (r < -PI) r += twoPi
        return r
    }
}
