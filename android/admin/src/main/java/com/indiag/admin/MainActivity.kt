package com.indiag.admin

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The administrator's phone: collection status, the vehicle, the key for pairing, and the sessions. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var fingerprint: TextView
    private lateinit var sessions: LinearLayout

    /** Keeps the content clear of the status and navigation bars, which Android 15 and later draw under it. */
    private fun fitSystemBars(root: View) {
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun text(content: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        this.text = content
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        status = text("")
        fingerprint = text("Making the key…")
        sessions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        column.addView(text("Indiag admin", 22f, bold = true))
        column.addView(status)
        column.addView(button("Collect now") { collectNow() })
        column.addView(button("Play recordings") { startActivity(Intent(this, PlayerActivity::class.java)) })
        column.addView(button("Accounts and cars") { startActivity(Intent(this, AccountsActivity::class.java)) })
        column.addView(text("Key for pairing sensor phones", 18f, bold = true))
        column.addView(fingerprint)
        column.addView(button("Share public key") { sharePublicKey() })
        column.addView(text("Sessions", 18f, bold = true))
        column.addView(sessions)
        setContentView(ScrollView(this).apply {
            addView(column)
            fitSystemBars(this)
        })

        CollectJob.schedule(this)
        // The key takes a few seconds to make the first time.
        Thread {
            val print = AdminKey.fingerprint()
            runOnUiThread { fingerprint.text = "Key $print" }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val settings = Settings(this)
        status.text = (if (settings.configured) "Relay configured.\n" else "Relay not configured. Set it up from the laptop (tools/setup_admin.py).\n") +
            settings.lastRun
        sessions.removeAllViews()
        val all = settings.store.sessions().reversed()
        if (all.isEmpty()) sessions.addView(text("Nothing collected yet."))
        for (session in all) {
            val megabytes = settings.store.bytes(session) / 1e6
            sessions.addView(button("${Work.title(this, session)}   ${"%.1f".format(megabytes)} MB") {
                startActivity(Intent(this, ReportActivity::class.java)
                    .putExtra("device", session.device).putExtra("session", session.session))
            })
        }
    }

    private fun collectNow() {
        status.text = "Collecting…"
        Thread {
            Work.collect(this)
            runOnUiThread { refresh() }
        }.start()
    }

    private fun sharePublicKey() {
        Thread {
            val pem = AdminKey.pem()
            runOnUiThread {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, pem)
                    .putExtra(Intent.EXTRA_SUBJECT, "Indiag admin public key"), "Share public key"))
            }
        }.start()
    }
}
