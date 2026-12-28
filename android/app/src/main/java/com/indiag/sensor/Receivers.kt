package com.indiag.sensor

import android.annotation.SuppressLint
import android.app.admin.DeviceAdminReceiver
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AdminReceiver : DeviceAdminReceiver()

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        CaptureService.start(context, intent.action ?: "boot")
    }
}

/** Bluetooth devices connecting and disconnecting; only the configured car matters. */
class CarReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val up = intent.action == BluetoothDevice.ACTION_ACL_CONNECTED
        if (device.address.uppercase() in Pairing.cars(context)) {
            CaptureService.connection(context, device.address, up)
        }
    }
}

/** Development controls, sent with "adb shell am broadcast". */
class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "com.indiag.sensor.ID" -> resultData = Pairing.deviceId(context)
            "com.indiag.sensor.PAIR" -> {
                val paired = Pairing.save(
                    context,
                    intent.getStringExtra("url"),
                    intent.getStringExtra("token"),
                    intent.getStringExtra("fingerprint"),
                    intent.getStringExtra("recipient"),
                )
                resultData = if (paired) "paired" else "rejected"
            }
            "com.indiag.sensor.START" -> CaptureService.force(context, true)
            "com.indiag.sensor.STOP" -> CaptureService.force(context, false)
            "com.indiag.sensor.CAR" -> {
                Pairing.saveCars(context, intent.getStringExtra("address").orEmpty())
                CaptureService.start(context, "car configured")
                resultData = Pairing.cars(context).joinToString(",")
            }
            "com.indiag.sensor.BONDED" -> resultData = bonded(context)
            "com.indiag.sensor.SIMULATE" -> CaptureService.connection(
                context, intent.getStringExtra("address").orEmpty(), intent.getStringExtra("state") == "up",
            )
            "com.indiag.sensor.APPS" -> {
                intent.getStringExtra("pause")?.let { AppControl.setPause(context, it) }
                intent.getStringExtra("qa")?.let { AppControl.setQa(context, it == "on") }
                resultData = "pause=${AppControl.pausePackages(context).joinToString(",")}; qa=${AppControl.qa(context)}; " +
                    "snapshots available=${Qa.capture != null}"
            }
            "com.indiag.sensor.RELEASE" -> {
                context.stopService(Intent(context, CaptureService::class.java))
                DeviceOwner.release(context)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun bonded(context: Context): String = try {
        context.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
            .joinToString("; ") { "${it.address} ${it.name}" }
    } catch (e: SecurityException) {
        "Bluetooth permission not granted"
    }
}
