package com.indiag.sensor

import android.content.Context
import android.content.pm.ApplicationInfo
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

    /**
     * [fingerprint] pins the laptop's own certificate; leave it empty for the relay, which has an
     * ordinary one. A relay holds data for others to collect, so it needs [recipient]: the
     * administrator's public key (base64 X.509), used to encrypt everything before it leaves the phone.
     */
    fun save(
        context: Context,
        url: String?,
        token: String?,
        fingerprint: String?,
        recipient: String? = null,
    ): Boolean {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val allowed = url?.startsWith("https://") == true || (debuggable && url?.startsWith("http://10.0.2.2") == true)
        if (!allowed || token.isNullOrEmpty()) return false
        val pin = fingerprint.orEmpty()
        if (pin.isNotEmpty() && pin.length != 64) return false
        val key = recipient.orEmpty()
        if (key.isNotEmpty() && RsaSealer.parse(key) == null) return false
        if (pin.isEmpty() && key.isEmpty()) return false
        return prefs(context).edit()
            .putString("url", url).putString("token", token)
            .putString("fingerprint", pin).putString("recipient", key)
            .commit()
    }

    /** Encrypts uploads for the administrator, or null when this phone is paired with the laptop directly. */
    fun sealer(context: Context): Sealer? =
        prefs(context).getString("recipient", null)?.takeIf { it.isNotEmpty() }
            ?.let { RsaSealer.parse(it) }?.let { RsaSealer(it) }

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
            prefs.getString("fingerprint", null),
        )
    }
}
