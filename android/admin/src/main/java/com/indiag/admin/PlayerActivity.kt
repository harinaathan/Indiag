package com.indiag.admin

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.AdapterView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.indiag.admin.core.Analysis
import com.indiag.admin.core.Equipment
import com.indiag.admin.core.Timeline
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A media player for the collected chunks: in time order, grouped by date and hour, played one
 * after another. The map shows the track, the vehicle's lean and bumps, and the vibration spectrum.
 */
class PlayerActivity : Activity(), Player.Listener {
    private sealed class Row {
        class Day(val text: String) : Row()
        class Hour(val text: String) : Row()
        class Item(val index: Int, val text: String) : Row()
    }

    private var player: Player? = null
    private var allChunks: List<Timeline.Chunk> = emptyList()
    private var chunks: List<Timeline.Chunk> = emptyList()
    private lateinit var registry: com.indiag.admin.core.Registry
    private lateinit var settings: Settings
    private lateinit var accountSpinner: Spinner
    private lateinit var deviceSpinner: Spinner
    private var accountChoices: List<String> = emptyList()
    private var deviceChoices: List<String> = emptyList()
    private var filtering = false
    private var rows: List<Row> = emptyList()
    private var selected = -1
    private var mode = ChunkData.Mode.PLAIN
    private var seekFrom = 0.0
    private var dragging = false
    private val sent = HashSet<Int>()

    private lateinit var surface: GLSurfaceView
    private lateinit var scene: Scene
    private lateinit var hud: HudView
    private lateinit var title: TextView
    private lateinit var position: SeekBar
    private lateinit var list: ListView
    private lateinit var playPause: Button
    private lateinit var modeButton: Button
    private lateinit var speedButton: Button
    private val speeds = doubleArrayOf(0.5, 0.75, 1.0, 1.5, 2.0, 4.0)
    private var speedAt = 2

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; minWidth = 0; minimumWidth = 0
        setPadding(dp(4), 0, dp(4), 0)
        layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        setOnClickListener { action() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        registry = settings.registry
        allChunks = Timeline.load(settings.store)
        chunks = allChunks
        rows = buildRows()

        scene = Scene(TileSource(java.io.File(cacheDir, "tiles")))
        surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(scene)
        }
        hud = HudView(this)
        val stage = FrameLayout(this).apply {
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(hud, FrameLayout.LayoutParams(-1, -1))
        }
        title = TextView(this).apply { textSize = 14f; setPadding(dp(12), dp(4), dp(12), 0); text = if (chunks.isEmpty()) "Nothing collected yet." else "Choose a chunk." }
        position = SeekBar(this).apply {
            max = 600
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, p: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(bar: SeekBar) { dragging = false; player?.seekTo(bar.progress / 10.0) }
            })
        }
        playPause = button("Play") { togglePlay() }
        modeButton = button(mode.label) { cycleMode() }
        speedButton = button("1×") { cycleSpeed() }
        val transport = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("⏮") { ensure()?.previous() })
            addView(button("−30") { ensure()?.skip(-30.0) })
            addView(button("−10") { ensure()?.skip(-10.0) })
            addView(playPause)
            addView(button("Stop") { player?.stop() })
            addView(button("+10") { ensure()?.skip(10.0) })
            addView(button("+30") { ensure()?.skip(30.0) })
            addView(button("⏭") { ensure()?.next() })
        }
        val options = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; addView(modeButton); addView(speedButton) }
        accountSpinner = Spinner(this); deviceSpinner = Spinner(this)
        val pick = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) { if (!filtering) applyFilter(p === accountSpinner) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        accountSpinner.onItemSelectedListener = pick; deviceSpinner.onItemSelectedListener = pick
        val filters = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(accountSpinner, LinearLayout.LayoutParams(0, -2, 1f)); addView(deviceSpinner, LinearLayout.LayoutParams(0, -2, 1f))
        }

        list = ListView(this)
        list.adapter = object : ArrayAdapter<Row>(this, 0, rows) {
            override fun getViewTypeCount() = 3
            override fun getItemViewType(position: Int) = when (rows[position]) { is Row.Day -> 0; is Row.Hour -> 1; else -> 2 }
            override fun isEnabled(position: Int) = rows[position] is Row.Item
            override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
                val tv = (convert as? TextView) ?: TextView(context)
                when (val r = rows[position]) {
                    is Row.Day -> { tv.text = r.text; tv.textSize = 17f; tv.setTypeface(null, Typeface.BOLD); tv.setPadding(dp(12), dp(10), dp(12), dp(2)); tv.setBackgroundColor(Color.rgb(225, 230, 240)) }
                    is Row.Hour -> { tv.text = r.text; tv.textSize = 14f; tv.setTypeface(null, Typeface.BOLD); tv.setPadding(dp(20), dp(6), dp(12), dp(2)); tv.setBackgroundColor(Color.rgb(238, 240, 246)) }
                    is Row.Item -> {
                        tv.text = (if (r.index == selected) "▶ " else "    ") + r.text; tv.textSize = 15f; tv.setTypeface(null, Typeface.NORMAL)
                        tv.setPadding(dp(28), dp(10), dp(12), dp(10)); tv.setBackgroundColor(if (r.index == selected) Color.rgb(255, 235, 200) else Color.TRANSPARENT)
                    }
                }
                return tv
            }
        }
        list.setOnItemClickListener { _, _, p, _ -> (rows[p] as? Row.Item)?.let { ensure()?.play(it.index) } }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
            }
            addView(stage, LinearLayout.LayoutParams(-1, 0, 5f))
            addView(title); addView(position); addView(transport); addView(options); addView(filters)
            addView(list, LinearLayout.LayoutParams(-1, 0, 4f))
        })
        setupFilters()
    }

    private val ALL_ACCOUNTS = "All accounts"
    private val NO_ACCOUNT = "Not in an account"
    private val ALL_PHONES = "All sensor phones"

    private fun phoneName(id: String) = registry.device(id).label.ifEmpty { id.take(8) }

    /** Fills both choosers from what is collected, restoring the last choice. */
    private fun setupFilters() {
        filtering = true
        val present = allChunks.map { it.device }.distinct()
        accountChoices = listOf(ALL_ACCOUNTS) + registry.accountNames().filter { a -> present.any { registry.accountOf(it) == a } } +
            (if (present.any { registry.accountOf(it) == null }) listOf(NO_ACCOUNT) else emptyList())
        accountSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, accountChoices)
        accountSpinner.setSelection(accountChoices.indexOf(settings.playerAccount.ifEmpty { ALL_ACCOUNTS }).coerceAtLeast(0))
        fillDevices(settings.playerDevice)
        filtering = false
        applyFilter(false)
    }

    private fun fillDevices(keep: String) {
        val account = accountChoices[accountSpinner.selectedItemPosition]
        val present = allChunks.map { it.device }.distinct().filter { accountMatches(account, it) }
        deviceChoices = listOf("") + present
        deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(ALL_PHONES) + present.map(::phoneName))
        deviceSpinner.setSelection(deviceChoices.indexOf(keep).coerceAtLeast(0))
    }

    private fun accountMatches(account: String, device: String) = when (account) {
        ALL_ACCOUNTS -> true
        NO_ACCOUNT -> registry.accountOf(device) == null
        else -> registry.accountOf(device) == account
    }

    private fun applyFilter(accountChanged: Boolean) {
        if (accountChanged) { filtering = true; fillDevices(""); filtering = false }
        val account = accountChoices.getOrElse(accountSpinner.selectedItemPosition) { ALL_ACCOUNTS }
        val device = deviceChoices.getOrElse(deviceSpinner.selectedItemPosition) { "" }
        settings.playerAccount = if (account == ALL_ACCOUNTS) "" else account
        settings.playerDevice = device
        player?.release(); player = null
        selected = -1; sent.clear(); scene.clearTracks()
        chunks = allChunks.filter { accountMatches(account, it.device) && (device.isEmpty() || it.device == device) }
        rows = buildRows()
        (list.adapter as ArrayAdapter<Row>).apply { clear(); addAll(rows) }
        title.text = if (chunks.isEmpty()) "Nothing collected for this choice." else "Choose a chunk."
    }

    private fun buildRows(): List<Row> {
        val zone = ZoneId.systemDefault()
        val day = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())
        val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault())
        val out = ArrayList<Row>()
        for (d in Timeline.group(chunks, zone)) {
            out += Row.Day(day.format(d.date))
            for (h in d.hours) {
                out += Row.Hour("%02d:00  (%d chunks)".format(h.hour, h.chunks.size))
                for (c in h.chunks) out += Row.Item(chunks.indexOf(c),
                    "${clock.format(Instant.ofEpochMilli(c.startUtcMs).atZone(zone))}   ${c.durationMs / 1000} s")
            }
        }
        return out
    }

    private fun ensure(): Player? {
        if (chunks.isEmpty()) return null
        return player ?: Player(chunks, this).also { player = it; it.mode = mode }
    }

    private fun togglePlay() {
        val p = ensure() ?: return
        if (p.isPlaying) p.pause() else p.play(if (selected < 0) 0 else -1)
    }

    private fun cycleMode() {
        mode = ChunkData.Mode.values()[(mode.ordinal + 1) % 3]
        modeButton.text = mode.label
        player?.let { it.mode = mode; it.refresh() }
    }

    private fun cycleSpeed() {
        speedAt = (speedAt + 1) % speeds.size
        speedButton.text = "${speeds[speedAt]}×".replace(".0×", "×")
        player?.speed = speeds[speedAt]
    }

    // Called on the player's thread.
    override fun onPosition(data: ChunkData, index: Int, seconds: Double, playing: Boolean) {
        val (hz, power) = data.spectrum(seconds)
        val frame = data.frameAt(seconds)
        scene.origin = player?.origin
        if (sent.add(index) && data.fixes.size >= 2) {
            scene.setTrack(index, DoubleArray(data.frames.size) { data.frames[it].east ?: 0.0 },
                DoubleArray(data.frames.size) { data.frames[it].north ?: 0.0 })
        }
        if (frame != null) {
            scene.pose = Scene.Pose(frame.east ?: 0.0, frame.north ?: 0.0, frame.headingDeg, frame.rollDeg, frame.pitchDeg,
                // Suspension travel for a bump: a visual cue, not a measured displacement.
                (frame.bump[2] * 0.012).coerceIn(-0.12, 0.12), frame.speedMps ?: 0.0)
        }
        val c0 = chunks.getOrNull(index)
        val car = c0?.let { registry.carFor(it.device, it.session) }
        val labels = ArrayList<HudView.Label>()
        if (car != null && hz > 0) {
            val freqs = DoubleArray(power.size) { it * hz }
            val found = Analysis.peaks(Analysis.Spectrum(freqs, power), count = 6, prominence = 4.0, lowest = 3.0)
            val speed = frame?.speedMps
            val rpm = Equipment.bestRpm(car, speed, found.map { it.freq }, hz)
            val sources = Equipment.sources(car, speed, rpm)
            for (p in found) Equipment.match(p.freq, sources, hz).firstOrNull()?.let { labels += HudView.Label(p.freq, it.source.part.substringBefore(" (").substringBefore(":").take(30)) }
        }
        val note = listOfNotNull(
            if (player?.origin == null) "No location yet: no map" else null,
            when {
                c0 == null -> null
                car != null -> "Car: ${car.name}"
                else -> "No car for this session: part names need one (Accounts and cars)"
            }).joinToString("\n")
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (selected != index) { selected = index; list.invalidateViews(); scrollTo(index) }
            hud.show(frame, hz, power, note, labels)
            playPause.text = if (playing) "Pause" else "Play"
            val c = chunks[index]
            title.text = "%s   %d/%d   %.0f / %.0f s".format(
                DateTimeFormatter.ofPattern("d MMM HH:mm:ss", Locale.getDefault()).format(Instant.ofEpochMilli(c.startUtcMs).atZone(ZoneId.systemDefault())),
                index + 1, chunks.size, seconds, data.seconds)
            if (!dragging) { position.max = (data.seconds * 10).toInt().coerceAtLeast(1); position.progress = (seconds * 10).toInt() }
        }
    }

    override fun onFinished() = runOnUiThread { playPause.text = "Play" }

    private fun scrollTo(index: Int) {
        val at = rows.indexOfFirst { it is Row.Item && it.index == index }
        if (at >= 0) list.smoothScrollToPosition(at)
    }

    override fun onResume() { super.onResume(); surface.onResume() }

    override fun onPause() { surface.onPause(); super.onPause() }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
    }
}
