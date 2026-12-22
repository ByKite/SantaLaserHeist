package com.bykite.laserheist.spatial

import com.bykite.laserheist.core.Vec3
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

const val GROUP_ROOM_MESH: UInt = 2u
const val GROUP_LASER_PROBE: UInt = 4u
const val GROUP_INTERACTION: UInt = 8u

class RoomSurfaceTagComponent(val isRealMesh: Boolean) : Component()
class VaultInteractTagComponent : Component()
class StartPadInteractTagComponent : Component()

fun Vec3.toSpatial(): Vector3 = Vector3(x, y, z)
fun Vector3.toCore(): Vec3 = Vec3(x, y, z)

fun Quat.rotateCore(v: Vec3): Vec3 {
    val qx = x
    val qy = y
    val qz = z
    val qw = w
    val ix = qw * v.x + qy * v.z - qz * v.y
    val iy = qw * v.y + qz * v.x - qx * v.z
    val iz = qw * v.z + qx * v.y - qy * v.x
    val iw = -qx * v.x - qy * v.y - qz * v.z
    return Vec3(
        ix * qw + iw * -qx + iy * -qz - iz * -qy,
        iy * qw + iw * -qy + iz * -qx - ix * -qz,
        iz * qw + iw * -qz + ix * -qy - iy * -qx,
    )
}

fun yawToward(from: Vec3, to: Vec3): Float {
    return atan2((to.x - from.x).toDouble(), (to.z - from.z).toDouble()).toFloat()
}

fun yawRadToQuat(yawRad: Float): Quat {
    val deg = Math.toDegrees(yawRad.toDouble()).toFloat()
    return EulerAngles(0f, deg, 0f).toQuat()
}

/**
 * Computes a quaternion rotating local `+Y` axis `(0, 1, 0)` onto arbitrary unit direction `dir`.
 * Handles both aligned and anti-parallel poles cleanly without NaN.
 */
fun directionToLocalUpQuat(dir: Vec3): Quat {
    val d = dir.normalized()
    val dot = d.y.coerceIn(-1f, 1f)
    if (dot > 0.9995f) return Quat.identity()
    if (dot < -0.9995f) return EulerAngles(180f, 0f, 0f).toQuat()
    // cross((0,1,0), d) = (d.z, 0, -d.x)
    val axis = Vec3(d.z, 0f, -d.x).normalized()
    val halfAngle = acos(dot.toDouble()).toFloat() * 0.5f
    val s = sin(halfAngle.toDouble()).toFloat()
    val c = cos(halfAngle.toDouble()).toFloat()
    return Quat(axis.x * s, axis.y * s, axis.z * s, c)
}
