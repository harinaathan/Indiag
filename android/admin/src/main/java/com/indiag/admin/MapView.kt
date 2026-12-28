package com.indiag.admin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.indiag.admin.core.Motion
import kotlin.math.log10
import kotlin.math.max

/**
 * The drive as a map without tiles: the recorded track on a metre grid (north up), the vehicle at
 * its place and heading, and the vibration spectrum drawn translucently over everything. Tiles
 * would need a network and an outside map provider, which this app does not use.
 */
class MapView(context: Context) : View(context) {
    class Track(val east: DoubleArray, val north: DoubleArray)

    private var tracks: List<Track> = emptyList()
    private var frame: Motion.Frame? = null
    private var binHz = 0.0
    private var power = DoubleArray(0)

    var metresAcross = 300.0

    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.rgb(30, 100, 200) }
    private val faint = Paint(line).apply { color = Color.argb(90, 30, 100, 200) }
    private val grid = Paint().apply { color = Color.argb(60, 0, 0, 0); strokeWidth = 1f }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * d; color = Color.DKGRAY }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 60, 40) }
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = Color.argb(160, 0, 0, 0) }
    private val bars = Paint().apply { color = Color.argb(95, 255, 140, 0) }

    fun setTracks(value: List<Track>) { tracks = value; invalidate() }

    fun show(f: Motion.Frame?, spectrumBinHz: Double, spectrum: DoubleArray) {
        frame = f; binHz = spectrumBinHz; power = spectrum; invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(244, 242, 235))
        val w = width.toFloat(); val h = height.toFloat()
        val f = frame
        val scale = (w / metresAcross).toFloat()
        val ce = f?.east ?: 0.0; val cn = f?.north ?: 0.0
        fun x(e: Double) = w / 2 + ((e - ce) * scale).toFloat()
        fun y(n: Double) = h / 2 - ((n - cn) * scale).toFloat()

        // Grid every 50 m.
        val step = 50.0
        var g = Math.floor((ce - metresAcross / 2) / step) * step
        while (g < ce + metresAcross / 2) { c.drawLine(x(g), 0f, x(g), h, grid); g += step }
        g = Math.floor((cn - h / scale / 2) / step) * step
        while (g < cn + h / scale / 2) { c.drawLine(0f, y(g), w, y(g), grid); g += step }
        c.drawText("50 m grid, north up", 8 * d, h - 8 * d, label)

        tracks.forEachIndexed { n, t ->
            val path = Path()
            for (i in t.east.indices) if (i == 0) path.moveTo(x(t.east[i]), y(t.north[i])) else path.lineTo(x(t.east[i]), y(t.north[i]))
            c.drawPath(path, if (n == tracks.size - 1) line else faint)
        }

        spectrumOverlay(c, w, h)
        if (f != null) vehicle(c, f, w / 2, h / 2)
        else c.drawText("No location in this chunk", 8 * d, 20 * d, label)
    }

    /** Power per frequency bin as translucent bars on a decibel scale, 0 to 250 Hz across the width. */
    private fun spectrumOverlay(c: Canvas, w: Float, h: Float) {
        if (power.size < 2 || binHz <= 0) return
        val top = h * 0.45f
        val maxHz = 250.0
        val shown = (maxHz / binHz).toInt().coerceAtMost(power.size - 1)
        val barW = w / shown
        for (k in 1..shown) {
            // -50 dB to +10 dB about 1 m/s² (amplitude), the range a road drive spans.
            val db = 20 * log10(max(power[k], 1e-6))
            val frac = ((db + 50) / 60).coerceIn(0.0, 1.0).toFloat()
            c.drawRect((k - 1) * barW, h - frac * top, k * barW, h, bars)
        }
        for (hz in listOf(0, 50, 100, 150, 200, 250)) c.drawText("$hz Hz", hz / maxHz.toFloat() * (w - 50 * d), h - 26 * d, label)
    }

    /**
     * Top-down car at the heading. The dark outline is where the car stands on the ground; the red
     * body is shifted from it by lean (roll sideways, pitch lengthways) so tilt can be seen. Bumps are arrows.
     */
    private fun vehicle(c: Canvas, f: Motion.Frame, cx: Float, cy: Float) {
        val len = 34 * d; val wid = 17 * d
        c.save()
        c.translate(cx, cy)
        c.rotate((f.headingDeg ?: 0.0).toFloat())
        c.drawRoundRect(-wid / 2, -len / 2, wid / 2, len / 2, 5 * d, 5 * d, ground)
        val side = (f.rollDeg.coerceIn(-15.0, 15.0) * 0.8 * d).toFloat()
        val fore = (-f.pitchDeg.coerceIn(-15.0, 15.0) * 0.8 * d).toFloat()
        c.drawRoundRect(-wid / 2 + side, -len / 2 + fore, wid / 2 + side, len / 2 + fore, 5 * d, 5 * d, body)
        c.drawRect(-wid / 2 + 2 * d + side, -len / 2 + 4 * d + fore, wid / 2 - 2 * d + side, -len / 2 + 10 * d + fore, Paint().apply { color = Color.argb(200, 255, 255, 255) })
        c.restore()
        val ax = f.bump[0]; val ay = f.bump[1]
        val arrow = Paint(line).apply { color = Color.rgb(0, 140, 70) }
        c.drawLine(cx, cy, cx + (ax * 12 * d).toFloat(), cy - (ay * 12 * d).toFloat(), arrow)
        val text = "roll %+.1f°  pitch %+.1f°  yaw %+.1f°/s\nbump x %+.2f y %+.2f z %+.2f m/s²%s".format(
            f.rollDeg, f.pitchDeg, f.yawRateDps, f.bump[0], f.bump[1], f.bump[2],
            f.speedMps?.let { "\n%.0f km/h".format(it * 3.6) } ?: "")
        var yy = 18 * d
        for (row in text.split("\n")) { c.drawText(row, 8 * d, yy, label); yy += 15 * d }
    }
}
