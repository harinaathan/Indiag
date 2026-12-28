package com.indiag.sensor

import android.content.Context

/**
 * What to do depending on the app in front, and the development-only screen snapshots.
 *
 * Rules are a list of app package names; while one of them is in the foreground the audio is
 * replaced by silence (so sound stays in step with vibration and location) and the matching rule is
 * recorded with the time. Vibration and location carry on. Set with
 * `adb shell am broadcast -n com.indiag.sensor/.ControlReceiver -a com.indiag.sensor.APPS --es pause "a.b,c.d" --es qa on`.
 */
object AppControl {
    private fun prefs(context: Context) = context.getSharedPreferences("app_control", Context.MODE_PRIVATE)

    fun pausePackages(context: Context): Set<String> = parse(prefs(context).getString("pause", ""))

    fun setPause(context: Context, csv: String?) = prefs(context).edit().putString("pause", parse(csv).joinToString(",")).apply()

    /** Whether screen snapshots are taken every [SNAPSHOT_SECONDS] s. Off unless switched on; only debug builds can take them. */
    fun qa(context: Context) = prefs(context).getBoolean("qa", false)

    fun setQa(context: Context, on: Boolean) = prefs(context).edit().putBoolean("qa", on).apply()

    const val SNAPSHOT_SECONDS = 5

    fun parse(csv: String?): Set<String> =
        csv.orEmpty().split(",").map { it.trim() }.filter { PACKAGE.matches(it) }.toSet()

    /** The rule that silences the audio while [foreground] is in front, or null. */
    fun rule(foreground: String?, pause: Set<String>): String? = foreground?.takeIf { it in pause }

    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
}

/** Where debug builds plug in their screenshot taker; the main build has none, so it never takes one. */
object Qa {
    /** Takes one screenshot and gives JPEG bytes (or null if it could not). Set by the debug-only service. */
    @Volatile var capture: ((onJpeg: (ByteArray?) -> Unit) -> Unit)? = null
}
