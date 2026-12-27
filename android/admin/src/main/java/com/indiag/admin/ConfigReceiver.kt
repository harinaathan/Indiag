package com.indiag.admin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Setup from the laptop over ADB, the only thing the laptop is needed for besides installing:
 *   CONFIG url, id, token   relay address and this administrator's credentials
 *   KEY                     the public key, base64 X.509, for pairing sensor phones
 *   PROFILE cylinders, idle_rpm
 *   COLLECT, STATUS, REPORT (device, session optional: the newest session)
 */
class ConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val settings = Settings(context)
        when (intent.action) {
            "com.indiag.admin.CONFIG" -> {
                val ok = settings.configure(
                    intent.getStringExtra("url"), intent.getStringExtra("id"), intent.getStringExtra("token"),
                )
                if (ok) CollectJob.schedule(context)
                resultData = if (ok) "configured" else "rejected"
            }
            "com.indiag.admin.PROFILE" -> {
                settings.cylinders = intent.getStringExtra("cylinders")?.toIntOrNull() ?: 0
                settings.idleRpm = intent.getStringExtra("idle_rpm")?.toDoubleOrNull() ?: 0.0
                resultData = "saved"
            }
            "com.indiag.admin.COLLECT" -> {
                CollectJob.now(context)
                resultData = "started"
            }
            "com.indiag.admin.STATUS" -> resultData = "configured=${settings.configured}; ${settings.lastRun}; " +
                "sessions=${settings.store.sessions().size}"
            // Making a key or a report takes longer than a receiver may run, so these go on a thread.
            "com.indiag.admin.KEY" -> async { AdminKey.publicKeyBase64() }
            "com.indiag.admin.REPORT" -> async {
                val device = intent.getStringExtra("device")
                val session = intent.getStringExtra("session")
                val all = settings.store.sessions()
                val chosen = all.firstOrNull { it.device == device && it.session == session } ?: all.lastOrNull()
                if (chosen == null) "no sessions" else Work.report(context, chosen)
            }
        }
    }

    private fun async(work: () -> String) {
        val pending = goAsync()
        Thread {
            try {
                pending.resultData = work()
            } catch (e: Exception) {
                pending.resultData = "failed: $e"
            } finally {
                pending.finish()
            }
        }.start()
    }
}
