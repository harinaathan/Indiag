package com.indiag.sensor

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

object DeviceOwner {
    private val PERMISSIONS = listOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        // Which app is in front. Not a runtime permission, so the grant may be refused; usage access is then set by hand.
        Manifest.permission.PACKAGE_USAGE_STATS,
    )

    private fun manager(context: Context) = context.getSystemService(DevicePolicyManager::class.java)
    private fun admin(context: Context) = ComponentName(context, AdminReceiver::class.java)

    fun isOwner(context: Context) = manager(context).isDeviceOwnerApp(context.packageName)

    /** Grants the runtime permissions and blocks force stop. Does nothing unless device owner. */
    fun provision(context: Context) {
        if (!isOwner(context)) return
        for (permission in PERMISSIONS) {
            runCatching {
                manager(context).setPermissionGrantState(
                    admin(context), context.packageName, permission,
                    DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
                )
            }
        }
        manager(context).setUserControlDisabledPackages(admin(context), listOf(context.packageName))
    }

    @Suppress("DEPRECATION")
    fun release(context: Context) {
        if (!isOwner(context)) return
        manager(context).setUserControlDisabledPackages(admin(context), emptyList())
        manager(context).clearDeviceOwnerApp(context.packageName)
    }
}
