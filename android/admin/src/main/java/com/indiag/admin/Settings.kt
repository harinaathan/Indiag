package com.indiag.admin

import android.content.Context
import android.content.pm.ApplicationInfo
import com.indiag.admin.core.HttpRelay
import com.indiag.admin.core.SessionStore
import java.io.File

/** Where the relay is, who this administrator is, and what is known about the vehicle. */
class Settings(private val context: Context) {
    private val prefs = context.getSharedPreferences("admin", Context.MODE_PRIVATE)
    private val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    val configured get() = prefs.contains("url") && prefs.contains("token")

    fun configure(url: String?, adminId: String?, token: String?): Boolean {
        val secure = url?.matches(Regex("https://[A-Za-z0-9.\\-]+(:\\d+)?")) == true
        // Plain HTTP only in debug builds, for testing against a relay on the development machine.
        val local = debuggable && url?.matches(Regex("http://[A-Za-z0-9.\\-]+(:\\d+)?")) == true
        if (!(secure || local) || token.isNullOrEmpty()) return false
        if (!adminId.isNullOrEmpty() && !adminId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) return false
        return prefs.edit().putString("url", url).putString("admin_id", adminId.orEmpty())
            .putString("token", Secrets.seal(token)).commit()
    }

    fun relay(): HttpRelay? {
        val url = prefs.getString("url", null) ?: return null
        val token = prefs.getString("token", null)?.let { Secrets.open(it) } ?: return null
        return HttpRelay(url, prefs.getString("admin_id", "")?.ifEmpty { null }, token)
    }

    /** Number of cylinders, or 0 if unknown. */
    var cylinders: Int
        get() = prefs.getInt("cylinders", 0)
        set(value) = prefs.edit().putInt("cylinders", value).apply()

    /** Idle speed in rpm from the tachometer, or 0 if unknown. */
    var idleRpm: Double
        get() = prefs.getFloat("idle_rpm", 0f).toDouble()
        set(value) = prefs.edit().putFloat("idle_rpm", value.toFloat()).apply()

    var lastRun: String
        get() = prefs.getString("last_run", "Not collected yet").orEmpty()
        set(value) = prefs.edit().putString("last_run", value).apply()

    /** What the player was last set to show; empty means all. */
    var playerAccount: String
        get() = prefs.getString("player_account", "").orEmpty()
        set(value) = prefs.edit().putString("player_account", value).apply()

    var playerDevice: String
        get() = prefs.getString("player_device", "").orEmpty()
        set(value) = prefs.edit().putString("player_device", value).apply()

    /** Accounts, sensor phones and cars. Never leaves this phone. */
    val registry get() = com.indiag.admin.core.Registry(File(context.filesDir, "registry.json"))

    val store get() = SessionStore(File(context.filesDir, "sessions"))
}
