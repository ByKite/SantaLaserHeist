package com.bykite.laserheist.platform

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.bykite.laserheist.spatial.LaserHeistEngine
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import java.lang.ref.WeakReference

class LaunchActivity : SpatialLaunchActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Guard against duplicate SpatialLaunchActivity instances creating stacked AttachmentPanels
        val prev = currentActivityRef?.get()
        if (prev != null && prev !== this && !prev.isFinishing && !prev.isDestroyed) {
            prev.finish()
        }
        super.onCreate(savedInstanceState)
        currentActivityRef = WeakReference(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentActivityRef = WeakReference(this)
    }

    override fun onResume() {
        super.onResume()
        currentActivityRef = WeakReference(this)
        onPermissionsChangedListener?.invoke()
        LaserHeistEngine.notifyPermissionsUpdated()
    }

    override fun onDestroy() {
        if (currentActivityRef?.get() === this) {
            currentActivityRef = null
        }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SPATIAL_PERMISSIONS) {
            onPermissionsChangedListener?.invoke()
            LaserHeistEngine.onPermissionResultReceived()
        }
    }

    fun requestSpatialPermissionsIfNeeded() {
        val missing = REQUIRED_PERMISSIONS.filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQ_SPATIAL_PERMISSIONS)
        } else {
            onPermissionsChangedListener?.invoke()
        }
    }

    companion object {
        const val PERM_SPATIAL_DATA = "com.picovr.permission.SPATIAL_DATA"
        const val PERM_HAND_TRACKING = "com.picovr.permission.HAND_TRACKING"

        private const val REQ_SPATIAL_PERMISSIONS = 202624
        private val REQUIRED_PERMISSIONS = arrayOf(PERM_SPATIAL_DATA, PERM_HAND_TRACKING)

        @Volatile
        private var currentActivityRef: WeakReference<LaunchActivity>? = null

        @Volatile
        var onPermissionsChangedListener: (() -> Unit)? = null

        fun hasSpatialDataPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, PERM_SPATIAL_DATA) == PackageManager.PERMISSION_GRANTED

        fun hasHandTrackingPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, PERM_HAND_TRACKING) == PackageManager.PERMISSION_GRANTED

        fun requestPermissionsFromUi() {
            val act = currentActivityRef?.get() ?: return
            act.runOnUiThread { act.requestSpatialPermissionsIfNeeded() }
        }
    }
}
