package com.bykite.laserheist.spatial

import android.util.Log
import com.bykite.laserheist.core.BodyCollisionSolver
import com.bykite.laserheist.core.BodyPoseSample
import com.bykite.laserheist.core.Vec3
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlin.math.abs

data class DualHandTrackingSnapshot(
    val body: BodyPoseSample,
    val headRight: Vec3,
    val usingHandTracking: Boolean,
    val lootCarryPos: Vec3,
    val hasValidHmdPose: Boolean,
    val hasFreshPoseSinceResume: Boolean,
)

/**
 * 90 Hz upper-body & dual bare-hand pose tracker for 《圣诞大盗：激光潜行》:
 *  - Polls real 6DoF head pose (`HMDTrackingProvider`) and BOTH left/right hand joints
 *    (`PALM`, `WRIST`, `INDEX_TIP`) from `HandTrackingProvider`.
 *  - Converts Stage/World tracking coordinates into the scene `worldRoot` local coordinate frame
 *    via `convertPositionFrom / convertRotationFrom` per PICO Spatial SDK DataProvider guidelines.
 *  - Filters tracking drop glitches (`(0,0,0)` or `> 1.25m` from head) with 0.45s smooth hold.
 *  - Computes `lootCarryPos` so the stolen Mini Golden Gift hovers right above the player's
 *    right palm during Red-Alert Escape (falling back gracefully to lower-right HMD space).
 */
class DualHandBodyTracker {
    private val hmdProvider = HMDTrackingProvider()
    private val handProvider = HandTrackingProvider()

    private var hmdStarted = false
    private var handStarted = false

    private var lastHeadPos = Vec3(0f, 1.56f, 0f)
    private var lastHeadForward = Vec3.FORWARD
    private var lastHeadRight = Vec3.RIGHT
    private var hasValidHmdPose = false
    private var hasFreshPoseSinceResume = false
    private var lastRawHmdPos: Vec3? = null
    private var lastRawHmdRot: Quat? = null
    private var resumeBaselineRawPos: Vec3? = null
    private var resumeBaselineRawRot: Quat? = null

    private var leftHandSmooth: Vec3? = null
    private var leftWristSmooth: Vec3? = null
    private var leftLostSec = 1.0f

    private var rightHandSmooth: Vec3? = null
    private var rightWristSmooth: Vec3? = null
    private var rightLostSec = 1.0f

    fun start(allowHandTracking: Boolean) {
        if (!hmdStarted) {
            runCatching {
                hmdProvider.start()
                hmdStarted = true
            }.onFailure { Log.w(TAG, "HMDTrackingProvider start failed: ${it.message}") }
        }
        if (allowHandTracking && !handStarted) {
            runCatching {
                handProvider.start()
                handStarted = true
            }.onFailure { Log.w(TAG, "HandTrackingProvider start failed: ${it.message}") }
        }
    }

    fun tryEnableHandTracking() {
        if (handStarted) return
        runCatching {
            handProvider.start()
            handStarted = true
        }.onFailure { Log.w(TAG, "HandTrackingProvider enable failed: ${it.message}") }
    }

    fun markAwaitingFreshPose() {
        resumeBaselineRawPos = lastRawHmdPos
        resumeBaselineRawRot = lastRawHmdRot
        hasFreshPoseSinceResume = false
    }

    fun stop() {
        if (handStarted) {
            runCatching { handProvider.stop() }
            handStarted = false
        }
        if (hmdStarted) {
            runCatching { hmdProvider.stop() }
            hmdStarted = false
        }
    }

    fun sample(dt: Float, referenceRoot: Entity): DualHandTrackingSnapshot {
        val safeDt = dt.coerceIn(0.004f, 0.1f)
        pollHeadPose(referenceRoot)

        var leftValidNow = false
        var rightValidNow = false

        if (handStarted) {
            val data = runCatching { handProvider.latestData }.getOrNull()
            val blend = 0.62f

            // Left hand
            val lHand = data?.left
            val lPalm = toLocalJoint(lHand?.joint(HandJoint.Index.PALM)?.position, referenceRoot)
            val lWrist = toLocalJoint(lHand?.joint(HandJoint.Index.WRIST)?.position, referenceRoot)
            val lIndex = toLocalJoint(lHand?.joint(HandJoint.Index.INDEX_TIP)?.position, referenceRoot)
            if (lPalm != null && lWrist != null) {
                val tip = lIndex ?: lPalm
                val handRep = lPalm.lerp(tip, 0.45f)
                leftHandSmooth = leftHandSmooth?.lerp(handRep, blend) ?: handRep
                leftWristSmooth = leftWristSmooth?.lerp(lWrist, blend) ?: lWrist
                leftLostSec = 0f
                leftValidNow = true
            }

            // Right hand
            val rHand = data?.right
            val rPalm = toLocalJoint(rHand?.joint(HandJoint.Index.PALM)?.position, referenceRoot)
            val rWrist = toLocalJoint(rHand?.joint(HandJoint.Index.WRIST)?.position, referenceRoot)
            val rIndex = toLocalJoint(rHand?.joint(HandJoint.Index.INDEX_TIP)?.position, referenceRoot)
            if (rPalm != null && rWrist != null) {
                val tip = rIndex ?: rPalm
                val handRep = rPalm.lerp(tip, 0.45f)
                rightHandSmooth = rightHandSmooth?.lerp(handRep, blend) ?: handRep
                rightWristSmooth = rightWristSmooth?.lerp(rWrist, blend) ?: rWrist
                rightLostSec = 0f
                rightValidNow = true
            }
        }

        if (!leftValidNow) {
            leftLostSec += safeDt
            if (leftLostSec > HAND_HOLD_SEC) {
                leftHandSmooth = null
                leftWristSmooth = null
            }
        }
        if (!rightValidNow) {
            rightLostSec += safeDt
            if (rightLostSec > HAND_HOLD_SEC) {
                rightHandSmooth = null
                rightWristSmooth = null
            }
        }

        // Physics collision & Vault cracking ONLY consume live current-frame tracked hands so a lost
        // tracking pose can NEVER keep cracking the Vault or trigger ghost alarms!
        val liveLeftHand = if (leftValidNow) leftHandSmooth else null
        val liveLeftWrist = if (leftValidNow) leftWristSmooth else null
        val liveRightHand = if (rightValidNow) rightHandSmooth else null
        val liveRightWrist = if (rightValidNow) rightWristSmooth else null

        // Visual loot carry uses the 0.45s smooth hold so the mini Gift Box never flickers on brief palm rotation.
        val visualLeftHand = if (leftLostSec <= HAND_HOLD_SEC) leftHandSmooth else null
        val visualRightHand = if (rightLostSec <= HAND_HOLD_SEC) rightHandSmooth else null
        val usingHands = visualLeftHand != null || visualRightHand != null

        // Stolen Mini Golden Gift floats magically 9cm above player's right palm (or lower-right HUD fallback)
        val lootPos = when {
            visualRightHand != null -> visualRightHand + Vec3(0f, 0.095f, 0f)
            visualLeftHand != null -> visualLeftHand + Vec3(0f, 0.095f, 0f)
            else -> lastHeadPos + lastHeadRight * 0.28f - Vec3.UP * 0.24f + lastHeadForward * 0.48f
        }

        return DualHandTrackingSnapshot(
            body = BodyPoseSample(
                headPos = lastHeadPos,
                headForward = lastHeadForward,
                leftHandPos = liveLeftHand,
                leftWristPos = liveLeftWrist,
                rightHandPos = liveRightHand,
                rightWristPos = liveRightWrist,
            ),
            headRight = lastHeadRight,
            usingHandTracking = usingHands,
            lootCarryPos = lootPos,
            hasValidHmdPose = hasValidHmdPose,
            hasFreshPoseSinceResume = hasFreshPoseSinceResume,
        )
    }

    private fun pollHeadPose(referenceRoot: Entity) {
        val pose = runCatching { hmdProvider.latestData?.hmdPose }.getOrNull() ?: return
        val rawPos = pose.position.toCore()
        val rawRot = pose.rotation
        if (!rawPos.isFinite() || !isValidQuat(rawRot)) return

        val convertedPos = runCatching { referenceRoot.convertPositionFrom(pose.position, null).toCore() }
            .getOrDefault(rawPos)
        val convertedRot = runCatching { referenceRoot.convertRotationFrom(rawRot, null) }
            .getOrDefault(rawRot)
        if (!convertedPos.isFinite() || !isValidQuat(convertedRot)) return

        // Reject uninitialized zero-pose frames before SLAM/OpenXR tracking warms up.
        val isZeroIdentity = rawPos.lengthSquared() < 1e-6f &&
            abs(rawRot.x) < 1e-5f && abs(rawRot.y) < 1e-5f && abs(rawRot.z) < 1e-5f && abs(rawRot.w - 1f) < 1e-5f
        if (!hasValidHmdPose && isZeroIdentity) return

        val basePos = resumeBaselineRawPos
        val baseRot = resumeBaselineRawRot
        if (!hasFreshPoseSinceResume) {
            val moved = basePos == null || rawPos.distanceTo(basePos) > 0.0015f
            val rotated = baseRot == null ||
                abs(rawRot.x - baseRot.x) + abs(rawRot.y - baseRot.y) +
                abs(rawRot.z - baseRot.z) + abs(rawRot.w - baseRot.w) > 0.002f
            if (moved || rotated) {
                hasFreshPoseSinceResume = true
            }
        }

        lastRawHmdPos = rawPos
        lastRawHmdRot = rawRot
        lastHeadPos = convertedPos
        lastHeadForward = convertedRot.rotateCore(Vec3.FORWARD).normalized()
        lastHeadRight = convertedRot.rotateCore(Vec3.RIGHT).normalized()
        hasValidHmdPose = true
    }

    private fun toLocalJoint(raw: Vector3?, referenceRoot: Entity): Vec3? {
        if (raw == null) return null
        val rawCore = raw.toCore()
        if (!rawCore.isFinite() || rawCore.lengthSquared() < 1e-4f) return null
        val local = runCatching { referenceRoot.convertPositionFrom(raw, null).toCore() }
            .getOrDefault(rawCore)
        if (!local.isFinite()) return null
        return if (local.distanceTo(lastHeadPos) <= BodyCollisionSolver.MAX_VALID_HAND_DIST_FROM_HEAD_M) {
            local
        } else {
            null
        }
    }

    private fun isValidQuat(q: Quat): Boolean {
        if (!q.x.isFinite() || !q.y.isFinite() || !q.z.isFinite() || !q.w.isFinite()) return false
        val normSq = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w
        return normSq > 1e-4f
    }

    companion object {
        private const val TAG = "LaserBodyTracker"
        private const val HAND_HOLD_SEC = 0.45f
    }
}
