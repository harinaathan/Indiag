package com.indiag.admin

import android.content.Context
import com.indiag.admin.core.Analysis
import com.indiag.admin.core.Collector
import com.indiag.admin.core.SessionStore
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** What the administrator's phone does: collect from the relay, then analyse on request. */
object Work {
    private val running = AtomicBoolean(false)

    /** Collects whatever is waiting on the relay and returns a short account of it. */
    fun collect(context: Context): String {
        if (!running.compareAndSet(false, true)) return "A collection is already running."
        val settings = Settings(context)
        try {
            val relay = settings.relay() ?: return "Not configured: no relay address or credentials."
            val text = try {
                val outcome = Collector(relay, settings.store, AdminKey::unwrap).run()
                syncAccounts(settings, relay)
                // A session that gained chunks needs its report made again.
                for ((device, session) in outcome.changed) {
                    File(settings.store.root, "$device/$session").listFiles { f -> f.name.startsWith("report") }
                        ?.forEach { it.delete() }
                }
                stamp("collected ${outcome.collected} chunks, ${outcome.alreadyHeld} already held" +
                    if (outcome.problems.isEmpty()) "" else ", ${outcome.problems.size} problems:\n" +
                        outcome.problems.joinToString("\n") { "  $it" })
            } catch (e: IOException) {
                stamp("could not reach the relay (${e.message})")
            }
            settings.lastRun = text
            return text
        } finally {
            running.set(false)
        }
    }

    /**
     * Takes each sensor phone's account from the relay, for phones not yet placed in one here.
     * A placement made on this phone is never overwritten. Failing to reach the list is not an error.
     */
    private fun syncAccounts(settings: Settings, relay: com.indiag.admin.core.RelayApi) {
        try {
            val registry = settings.registry
            for ((id, account) in relay.devices()) {
                if (account == null || !com.indiag.admin.core.Registry.NAME.matches(account)) continue
                if (registry.accountOf(id) != null) continue
                registry.addAccount(account)
                val known = registry.device(id)
                registry.assign(id, account, known.label, null)
            }
        } catch (e: Exception) {
            // The relay predates the device list, or the network dropped: assign by hand instead.
        }
    }

    private fun stamp(text: String) =
        SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date()) + ": " + text

    /** The report for one session, made now if it has not been made since the data or the car changed. */
    fun report(context: Context, session: SessionStore.Session): String {
        val settings = Settings(context)
        val car = settings.registry.carFor(session.device, session.session)
        // A car's details, or the older single set of numbers when no car is chosen.
        val cylinders = (car?.cylinders ?: settings.cylinders).takeIf { it > 0 }
        val rpm = (car?.idleRpm ?: settings.idleRpm).takeIf { it > 0 }
        val cache = File(session.dir, "report-c${cylinders ?: 0}-r${rpm?.toInt() ?: 0}.md")
        if (cache.isFile) return cache.readText()
        val text = Analysis.report(Analysis.analyse(Analysis.load(session.dir), cylinders, rpm))
        session.dir.listFiles { f -> f.name.startsWith("report") }?.forEach { it.delete() }
        cache.writeText(text)
        return text
    }

    /** Date, then the sensor phone's name (or the start of its id) and account. */
    fun title(context: Context, session: SessionStore.Session): String {
        val started = session.session.toLongOrNull()?.let {
            SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault()).format(Date(it))
        } ?: session.session
        val registry = Settings(context).registry
        val device = registry.device(session.device).label.ifEmpty { session.device.take(8) }
        val account = registry.accountOf(session.device)
        return "$started  ($device${account?.let { ", $it" } ?: ""})"
    }
}
