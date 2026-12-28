package com.indiag.admin

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One session's report, made on this phone. */
class ReportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        val session = settings.store.sessions().firstOrNull {
            it.device == intent.getStringExtra("device") && it.session == intent.getStringExtra("session")
        }
        if (session == null) {
            finish()
            return
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val body = TextView(this).apply {
            text = "Analysing… a long session can take a minute."
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
        }
        val share = Button(this).apply { text = "Share report"; isEnabled = false }
        val delete = Button(this).apply {
            text = "Delete this session from the phone"
            setOnClickListener {
                AlertDialog.Builder(this@ReportActivity)
                    .setMessage("Delete the recordings and report of this session? They exist nowhere else.")
                    .setPositiveButton("Delete") { _, _ ->
                        settings.store.delete(session)
                        finish()
                    }
                    .setNegativeButton("Keep", null).show()
            }
        }
        setContentView(ScrollView(this).apply {
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(LinearLayout(this@ReportActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                addView(TextView(this@ReportActivity).apply { text = Work.title(this@ReportActivity, session); textSize = 18f })
                addView(carChooser(session))
                addView(share)
                addView(body)
                addView(delete)
            })
        })
        Thread {
            val report = try {
                Work.report(this, session)
            } catch (e: Exception) {
                "The analysis failed: $e"
            }
            runOnUiThread {
                body.text = report
                share.isEnabled = true
                share.setOnClickListener {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "Share report"))
                }
            }
        }.start()
    }

    /** Shows the car this session is processed with, and lets the owner pick another of the account's cars. */
    private fun carChooser(session: com.indiag.admin.core.SessionStore.Session): Button {
        val registry = Settings(this).registry
        val account = registry.accountOf(session.device)
        val cars = account?.let { registry.cars(it) }.orEmpty()
        val current = registry.carFor(session.device, session.session)
        return Button(this).apply {
            isAllCaps = false
            text = when {
                account == null -> "Sensor phone not in an account: set it up under Accounts and cars"
                cars.isEmpty() -> "No car in $account yet: add one under Accounts and cars"
                current == null -> "Car: choose one (account $account has ${cars.size})"
                else -> "Car: ${current.name} (change)"
            }
            isEnabled = cars.isNotEmpty()
            setOnClickListener {
                Ui.choose(this@ReportActivity, "Car for this session", cars.map { it.name }) { i ->
                    registry.setSessionCar(session.device, session.session, cars[i].id)
                    recreate()
                }
            }
        }
    }
}
