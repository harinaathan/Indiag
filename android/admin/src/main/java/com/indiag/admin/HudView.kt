package com.indiag.admin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import com.indiag.admin.core.Motion
import kotlin.math.log10
import kotlin.math.max

/** Transparent layer over the 3D scene: the vibration spectrum as translucent bars, and the motion numbers. */
class HudView(context: Context) : View(context) {
    private var frame: Motion.Frame? = null
    private var binHz = 0.0
    private var power = DoubleArray(0)
    private var note = ""
    /** Space taken by the bars above and below, in pixels, which the readouts and the spectrum keep clear of. */
    var topInset = 0f
    var bottomInset = 0f
    private var labels: List<Label> = emptyList()

    /** A candidate part for a peak at [hz]. */
    class Label(val hz: Double, val text: String)

    private val d = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12 * d; color = Color.BLACK; setShadowLayer(3 * d, 0f, 0f, Color.WHITE)
    }
    private val bars = Paint().apply { color = Color.argb(110, 255, 140, 0) }
    private val mark = Paint().apply { color = Color.argb(200, 160, 60, 0); strokeWidth = 1.5f * resources.displayMetrics.density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * resources.displayMetrics.density; color = Color.rgb(90, 30, 0); setShadowLayer(3f, 0f, 0f, Color.WHITE)
    }

    fun show(f: Motion.Frame?, spectrumBinHz: Double, spectrum: DoubleArray, status: String, parts: List<Label> = emptyList()) {
        frame = f; binHz = spectrumBinHz; power = spectrum; note = status; labels = parts; invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        spectrum(c, w, h - bottomInset)
        var y = topInset + 18 * d
        val f = frame
        val rows = if (f == null) listOf("No motion data in this chunk") else listOf(
            "roll %+.1f°  pitch %+.1f°  yaw %+.1f°/s".format(f.rollDeg, f.pitchDeg, f.yawRateDps),
            "bump fwd %+.2f  side %+.2f  up %+.2f m/s²".format(f.bump[0], f.bump[1], f.bump[2]),
            f.speedMps?.let { "%.0f km/h".format(it * 3.6) } ?: "",
            if (f.steadiness < 0.5) "phone orientation unsettled (being handled?)" else "")
        for (row in rows + note) { if (row.isNotEmpty()) c.drawText(row, 8 * d, y, text); y += 15 * d }
    }

    /** Power per 0-250 Hz bin on a decibel scale (-50 to +10 dB re 1 m/s²), rising from the bottom edge. */
    private fun spectrum(c: Canvas, w: Float, h: Float) {
        if (power.size < 2 || binHz <= 0) return
        val top = h * 0.4f
        val shown = (250.0 / binHz).toInt().coerceAtMost(power.size - 1)
        val barW = w / shown
        for (k in 1..shown) {
            val frac = ((20 * log10(max(power[k], 1e-6)) + 50) / 60).coerceIn(0.0, 1.0).toFloat()
            c.drawRect((k - 1) * barW, h - frac * top, k * barW, h, bars)
        }
        for (hz in listOf(0, 50, 100, 150, 200)) c.drawText("$hz Hz", hz / 250f * w + 2 * d, h - 6 * d, text)
        // Candidate parts, written upward from the top of the bar at each labelled peak.
        for (l in labels) {
            val k = Math.round(l.hz / binHz).toInt().coerceIn(1, power.size - 1)
            val frac = ((20 * log10(max(power[k], 1e-6)) + 50) / 60).coerceIn(0.0, 1.0).toFloat()
            val x = (l.hz / 250f * w).toFloat()
            val y = h - frac * top - 6 * d
            c.drawLine(x, h, x, y + 3 * d, mark)
            c.save(); c.rotate(-90f, x, y); c.drawText("%.0f Hz  %s".format(l.hz, l.text), x, y - 3 * d, label); c.restore()
        }
    }
}
