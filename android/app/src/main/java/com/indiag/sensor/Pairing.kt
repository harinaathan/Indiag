package com.indiag.sensor

import android.content.Context
import java.util.UUID

/** The phone's identity, its server and the car's Bluetooth address. No account or vehicle data. */
object Pairing {
    private fun prefs(context: Context) = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    /** Random, made by the app: not a serial number or IMEI. */
    @Synchronized
    fun deviceId(context: Context): String =
        prefs(context).getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs(context).edit().putString("device_id", it).commit()
        }

    fun save(context: Context, url: String?, token: String?, fingerprint: String?): Boolean {
        if (url?.startsWith("https://") != true || token.isNullOrEmpty() || fingerprint?.length != 64) return false
        return prefs(context).edit()
            .putString("url", url).putString("token", token).putString("fingerprint", fingerprint)
            .commit()
    }

    private val ADDRESS = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

    fun cars(context: Context): Set<String> = prefs(context).getStringSet("cars", null).orEmpty()

    /** Comma-separated Bluetooth addresses; anything else is ignored. */
    fun saveCars(context: Context, addresses: String) {
        val valid = addresses.uppercase().split(",").map { it.trim() }.filter { ADDRESS.matches(it) }
        prefs(context).edit().putStringSet("cars", valid.toSet()).commit()
    }

    fun server(context: Context): HttpsServer? {
        val prefs = prefs(context)
        return HttpsServer(
            prefs.getString("url", null) ?: return null,
            deviceId(context),
            prefs.getString("token", null) ?: return null,
            prefs.getString("fingerprint", null) ?: return null,
        )
    }
}
