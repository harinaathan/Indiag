package com.indiag.admin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One timeline over the whole calendar and clock. Recorded stretches are filled, and the line carries
 * on unbroken through gaps. Dragging scrubs; letting go asks for that moment, and the player jumps to
 * the nearest recorded one. The window is everything recorded, a day, or an hour around the playhead.
 */
class TimelineView(context: Context) : View(context) {
    enum class Zoom(val label: String) { ALL("All"), DAY("Day"), HOUR("Hour") }

    var spans: List<LongArray> = emptyList()
        set(v) { field = v; invalidate() }
    /** Stretches to highlight, e.g. where the chosen app was in front. */
    var marks: List<LongArray> = emptyList()
        set(v) { field = v; invalidate() }
    var playhead = 0L
        set(v) { if (!scrubbing) field = v; invalidate() }
    var zoom = Zoom.ALL
        set(v) { field = v; invalidate() }
    var onSeek: (Long) -> Unit = {}

    private var scrubbing = false
    private var scrubAt = 0L
    private var frozen: Pair<Long, Long>? = null

    private val d = resources.displayMetrics.density
    private val zone = ZoneId.systemDefault()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 60, 60, 60); strokeWidth = 2 * d }
    private val span = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(46, 160, 90) }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 140, 0) }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 30, 30); strokeWidth = 2.5f * d }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 10 * d; textAlign = Paint.Align.CENTER }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(230, 30, 30, 30) }
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12 * d; textAlign = Paint.Align.CENTER }

    /** The time range on screen. */
    private fun window(): Pair<Long, Long> {
        frozen?.let { return it }
        val centre = playhead
        return when (zoom) {
            Zoom.DAY -> (centre - 12 * HOUR) to (centre + 12 * HOUR)
            Zoom.HOUR -> (centre - HOUR / 2) to (centre + HOUR / 2)
            Zoom.ALL -> {
                // The playhead counts only once it holds a real time.
                val from = listOfNotNull(spans.minOfOrNull { it[0] }, centre.takeIf { it > 0 }).minOrNull() ?: 0L
                val to = listOfNotNull(spans.maxOfOrNull { it[1] }, centre.takeIf { it > 0 }).maxOrNull() ?: MINUTE
                if (to - from < 2 * MINUTE) (from - MINUTE) to (to + MINUTE) else from to to
            }
        }
    }

    private fun xOf(t: Long, w: Pair<Long, Long>) = (t - w.first).toFloat() / (w.second - w.first) * width
    private fun timeOf(x: Float, w: Pair<Long, Long>) = w.first + (x.coerceIn(0f, width.toFloat()) / width * (w.second - w.first)).toLong()

    override fun onDraw(c: Canvas) {
        val w = window()
        val mid = height * 0.55f
        c.drawLine(0f, mid, width.toFloat(), mid, line)
        for (s in spans) bar(c, s, w, mid, span, 5 * d)
        for (m in marks) bar(c, m, w, mid, mark, 8 * d)
        ticks(c, w, mid)
        val x = xOf(if (scrubbing) scrubAt else playhead, w)
        c.drawLine(x, mid - 16 * d, x, mid + 16 * d, head)
        c.drawCircle(x, mid, 5 * d, head)
        if (scrubbing) {
            val text = FORMAT.format(Instant.ofEpochMilli(scrubAt).atZone(zone))
            val half = bubbleText.measureText(text) / 2 + 6 * d
            val cx = x.coerceIn(half, width - half)
            c.drawRoundRect(RectF(cx - half, 0f, cx + half, 20 * d), 6 * d, 6 * d, bubble)
            c.drawText(text, cx, 14 * d, bubbleText)
        }
    }

    private fun bar(c: Canvas, s: LongArray, w: Pair<Long, Long>, mid: Float, paint: Paint, half: Float) {
        if (s[1] < w.first || s[0] > w.second) return
        val a = xOf(maxOf(s[0], w.first), w); val b = xOf(minOf(s[1], w.second), w)
        c.drawRoundRect(RectF(a, mid - half, maxOf(b, a + 2 * d), mid + half), 2 * d, 2 * d, paint)
    }

    /** Labels at round times: the smallest step that leaves room for a label. */
    private fun ticks(c: Canvas, w: Pair<Long, Long>, mid: Float) {
        val minGap = 64 * d
        val step = STEPS.firstOrNull { (it.toFloat() / (w.second - w.first)) * width >= minGap } ?: STEPS.last()
        // Steps of a day or more are placed on local midnights, shorter ones on multiples of the step in local time.
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(w.first)).totalSeconds * 1000L
        var t = ((w.first + offset) / step) * step - offset
        var drawn = 0
        while (t <= w.second && drawn++ < 60) {
            if (t >= w.first) {
                val x = xOf(t, w)
                c.drawLine(x, mid + 10 * d, x, mid + 16 * d, line)
                val z = Instant.ofEpochMilli(t).atZone(zone)
                val text = when {
                    step >= DAY -> DATE.format(z)
                    z.hour == 0 && z.minute == 0 -> DATE.format(z)
                    else -> CLOCK.format(z)
                }
                c.drawText(text, x, height - 3 * d, tick)
            }
            t += step
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                frozen = window(); scrubbing = true; scrubAt = timeOf(e.x, frozen!!)
            }
            MotionEvent.ACTION_MOVE -> scrubAt = timeOf(e.x, frozen ?: window())
            MotionEvent.ACTION_UP -> {
                scrubbing = false; val t = scrubAt; frozen = null
                playhead = t; onSeek(t)
            }
            MotionEvent.ACTION_CANCEL -> { scrubbing = false; frozen = null }
        }
        invalidate()
        return true
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        private val STEPS = longArrayOf(MINUTE, 5 * MINUTE, 10 * MINUTE, 30 * MINUTE, HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR, DAY, 7 * DAY, 30 * DAY, 365 * DAY)
        private val FORMAT = DateTimeFormatter.ofPattern("d MMM HH:mm:ss", Locale.getDefault())
        private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    }
}
