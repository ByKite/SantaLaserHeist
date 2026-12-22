package com.bykite.laserheist.spatial

import android.util.Log
import com.bykite.laserheist.core.BodyCollisionSolver
import com.bykite.laserheist.core.BodyPoseSample
import com.bykite.laserheist.core.Vec3
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider

data class DualHandTrackingSnapshot(
    val body: BodyPoseSample,
    val headRight: Vec3,
    val usingHandTracking: Boolean,
    val lootCarryPos: Vec3,
)

/**
 * 90 Hz upper-body & dual bare-hand pose tracker for 《圣诞大盗：激光潜行》:
 *  - Polls real 6DoF head pose (`HMDTrackingProvider`) and BOTH left/right hand joints
 *    (`PALM`, `WRIST`, `INDEX_TIP`) from `HandTrackingProvider`.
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

    fun sample(dt: Float): DualHandTrackingSnapshot {
        val safeDt = dt.coerceIn(0.004f, 0.1f)
        pollHeadPose()

        var leftValidNow = false
        var rightValidNow = false

        if (handStarted) {
            val data = runCatching { handProvider.latestData }.getOrNull()
            val blend = 0.62f

            // Left hand
            val lHand = data?.left
            val lPalm = lHand?.joint(HandJoint.Index.PALM)?.position?.toCore()
            val lWrist = lHand?.joint(HandJoint.Index.WRIST)?.position?.toCore()
            val lIndex = lHand?.joint(HandJoint.Index.INDEX_TIP)?.position?.toCore()
            if (isValidJoint(lPalm) && isValidJoint(lWrist)) {
                val tip = if (isValidJoint(lIndex)) lIndex!! else lPalm!!
                val handRep = lPalm!!.lerp(tip, 0.45f)
                leftHandSmooth = leftHandSmooth?.lerp(handRep, blend) ?: handRep
                leftWristSmooth = leftWristSmooth?.lerp(lWrist!!, blend) ?: lWrist!!
                leftLostSec = 0f
                leftValidNow = true
            }

            // Right hand
            val rHand = data?.right
            val rPalm = rHand?.joint(HandJoint.Index.PALM)?.position?.toCore()
            val rWrist = rHand?.joint(HandJoint.Index.WRIST)?.position?.toCore()
            val rIndex = rHand?.joint(HandJoint.Index.INDEX_TIP)?.position?.toCore()
            if (isValidJoint(rPalm) && isValidJoint(rWrist)) {
                val tip = if (isValidJoint(rIndex)) rIndex!! else rPalm!!
                val handRep = rPalm!!.lerp(tip, 0.45f)
                rightHandSmooth = rightHandSmooth?.lerp(handRep, blend) ?: handRep
                rightWristSmooth = rightWristSmooth?.lerp(rWrist!!, blend) ?: rWrist!!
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
        )
    }

    private fun pollHeadPose() {
        val pose = runCatching { hmdProvider.latestData?.hmdPose }.getOrNull() ?: return
        val pos = pose.position.toCore()
        if (!pos.isFinite()) return
        lastHeadPos = pos
        lastHeadForward = pose.rotation.rotateCore(Vec3.FORWARD).normalized()
        lastHeadRight = pose.rotation.rotateCore(Vec3.RIGHT).normalized()
    }

    private fun isValidJoint(p: Vec3?): Boolean {
        if (p == null || !p.isFinite()) return false
        if (p.lengthSquared() < 1e-4f) return false
        return p.distanceTo(lastHeadPos) <= BodyCollisionSolver.MAX_VALID_HAND_DIST_FROM_HEAD_M
    }

    companion object {
        private const val TAG = "LaserBodyTracker"
        private const val HAND_HOLD_SEC = 0.45f
    }
}
