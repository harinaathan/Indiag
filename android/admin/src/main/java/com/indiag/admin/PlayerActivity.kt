package com.indiag.admin

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.indiag.admin.core.Analysis
import com.indiag.admin.core.AppLog
import com.indiag.admin.core.Equipment
import com.indiag.admin.core.Timeline
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The whole app: a chase-camera map over the full screen with everything laid over it. A bar at the top
 * chooses account, sensor phone and car and holds the menu; at the bottom are one timeline over the whole
 * calendar and the play controls; pulling the grip up shows the playlist, grouped by date and hour with the
 * apps that were in front. A small window shows the last screenshot with the app the log named.
 */
class PlayerActivity : Activity(), Player.Listener {
    private sealed class Row {
        class Day(val text: String) : Row()
        class Hour(val text: String) : Row()
        class Item(val index: Int, val time: String, val length: String, val apps: List<String>) : Row()
    }

    private lateinit var settings: Settings
    private lateinit var registry: com.indiag.admin.core.Registry
    private var allChunks: List<Timeline.Chunk> = emptyList()
    private var chunks: List<Timeline.Chunk> = emptyList()
    private var rows: List<Row> = emptyList()
    private var player: Player? = null
    private var selected = -1
    private var mode = ChunkData.Mode.PLAIN
    private val sent = HashSet<Int>()
    private var loaded = false
    private var lastWall = 0L

    // Choices, as made in the three drop-downs.
    private var selAccount = ""
    private var selDevice = ""
    private var selCar = ""
    private var accountChoices: List<String> = emptyList()
    private var deviceChoices: List<String> = emptyList()
    private var carChoices: List<String> = emptyList()
    private var filtering = false

    // Which apps were in front in each chunk (by folder), their names, and the app chosen to find.
    @Volatile private var appsByChunk: Map<String, List<String>> = emptyMap()
    @Volatile private var appNames: Map<String, String> = emptyMap()
    private var appFilter = ""

    private lateinit var scene: Scene
    private lateinit var surface: GLSurfaceView
    private lateinit var hud: HudView
    private lateinit var timeline: TimelineView
    private lateinit var nowPlaying: TextView
    private lateinit var playPause: Button
    private lateinit var modeButton: Button
    private lateinit var speedButton: Button
    private lateinit var zoomButton: Button
    private lateinit var accountSpinner: Spinner
    private lateinit var deviceSpinner: Spinner
    private lateinit var carSpinner: Spinner
    private lateinit var topBar: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var sheet: LinearLayout
    private lateinit var list: ListView
    private lateinit var chips: LinearLayout
    private lateinit var pip: LinearLayout
    private lateinit var pipImage: ImageView
    private lateinit var pipText: TextView
    private var pipBig = false
    private var pipShown: Any? = null
    private var sheetOpen = false

    private val speeds = doubleArrayOf(0.5, 0.75, 1.0, 1.5, 2.0, 4.0)
    private var speedAt = 2
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, weight: Float = 1f, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; minWidth = 0; minimumWidth = 0; textSize = 13f
        setPadding(dp(2), 0, dp(2), 0)
        layoutParams = LinearLayout.LayoutParams(0, dp(40), weight).apply { setMargins(dp(1), 0, dp(1), 0) }
        setOnClickListener { action() }
    }

    private fun panel(alpha: Int) = GradientDrawable().apply { setColor(Color.argb(alpha, 255, 255, 255)); cornerRadius = dp(10).toFloat() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        registry = settings.registry
        selAccount = settings.playerAccount; selDevice = settings.playerDevice

        scene = Scene(TileSource(java.io.File(cacheDir, "tiles")))
        surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2); setEGLConfigChooser(8, 8, 8, 8, 16, 0); setRenderer(scene)
        }
        hud = HudView(this)

        // ---- top bar: three choosers and the menu ----
        accountSpinner = Spinner(this); deviceSpinner = Spinner(this); carSpinner = Spinner(this)
        val choose = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) {
                if (filtering) return
                // Setting a spinner's selection in code reports back here too: act only on a real change.
                val changed = when {
                    p === accountSpinner -> accountChoices[i].takeUnless { it == ALL_ACCOUNTS }.orEmpty().let { v ->
                        (v != selAccount).also { if (it) { selAccount = v; selDevice = ""; selCar = "" } } }
                    p === deviceSpinner -> (deviceChoices[i] != selDevice).also { if (it) { selDevice = deviceChoices[i]; selCar = "" } }
                    else -> (carChoices[i] != selCar).also { if (it) selCar = carChoices[i] }
                }
                if (!changed) return
                settings.playerAccount = selAccount; settings.playerDevice = selDevice
                refresh(keepPlace = false)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        listOf(accountSpinner, deviceSpinner, carSpinner).forEach { it.onItemSelectedListener = choose }
        val menu = TextView(this).apply {
            text = "⋮"; textSize = 26f; gravity = Gravity.CENTER; setTextColor(Color.DKGRAY)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(44))
            setOnClickListener { showMenu(it) }
        }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = panel(215)
            setPadding(dp(4), 0, dp(2), 0)
            listOf(accountSpinner, deviceSpinner, carSpinner).forEach { addView(it, LinearLayout.LayoutParams(0, dp(44), 1f)) }
            addView(menu)
        }

        // ---- bottom: timeline and controls ----
        timeline = TimelineView(this).apply { onSeek = ::seekTo }
        nowPlaying = TextView(this).apply { textSize = 13f; setTextColor(Color.BLACK); setPadding(dp(8), 0, dp(8), 0); maxLines = 1 }
        playPause = button("Play", 1.4f) { togglePlay() }
        modeButton = button(mode.label, 2f) { cycleMode() }
        speedButton = button("1×") { cycleSpeed() }
        zoomButton = button(timeline.zoom.label) { timeline.zoom = TimelineView.Zoom.values()[(timeline.zoom.ordinal + 1) % 3]; zoomButton.text = timeline.zoom.label }
        val transport = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("⏮") { player?.previous() }); addView(button("−30") { player?.skip(-30.0) }); addView(button("−10") { player?.skip(-10.0) })
            addView(playPause); addView(button("Stop") { player?.stop() })
            addView(button("+10") { player?.skip(10.0) }); addView(button("+30") { player?.skip(30.0) }); addView(button("⏭") { player?.next() })
        }
        val options = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; addView(modeButton); addView(speedButton); addView(zoomButton) }
        val grip = TextView(this).apply {
            text = "▲  Playlist"; gravity = Gravity.CENTER; textSize = 12f; setTextColor(Color.DKGRAY)
            layoutParams = LinearLayout.LayoutParams(-1, dp(26))
        }
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = panel(225); setPadding(dp(4), 0, dp(4), dp(4))
            addView(grip); addView(nowPlaying); addView(timeline, LinearLayout.LayoutParams(-1, dp(58))); addView(transport); addView(options)
        }
        attachGrip(grip)

        // ---- the playlist, which slides up over the map ----
        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6), dp(4), dp(6), dp(4)) }
        list = ListView(this)
        list.adapter = adapter()
        list.setOnItemClickListener { _, _, p, _ -> (rows[p] as? Row.Item)?.let { play(it.index) } }
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = panel(240); visibility = View.INVISIBLE
            addView(HorizontalScrollView(this@PlayerActivity).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        // ---- picture-in-picture: the last screenshot and what the log said ----
        pipImage = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        pipText = TextView(this).apply { textSize = 11f; setTextColor(Color.WHITE); setPadding(dp(4), dp(2), dp(4), dp(2)) }
        pip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = GradientDrawable().apply { setColor(Color.argb(230, 20, 20, 20)); cornerRadius = dp(8).toFloat() }
            setPadding(dp(3), dp(3), dp(3), dp(3))
            addView(pipImage, LinearLayout.LayoutParams(-1, -2)); addView(pipText)
            setOnClickListener { pipBig = !pipBig; sizePip() }
        }

        val root = FrameLayout(this).apply {
            addView(surface, FrameLayout.LayoutParams(-1, -1)); addView(hud, FrameLayout.LayoutParams(-1, -1))
            addView(pip, FrameLayout.LayoutParams(dp(PIP_SMALL), -2, Gravity.END or Gravity.TOP))
            addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                (topBar.layoutParams as FrameLayout.LayoutParams).setMargins(dp(6) + bars.left, bars.top + dp(4), dp(6) + bars.right, 0)
                (controls.layoutParams as FrameLayout.LayoutParams).setMargins(dp(6) + bars.left, 0, dp(6) + bars.right, bars.bottom + dp(4))
                (pip.layoutParams as FrameLayout.LayoutParams).setMargins(0, bars.top + dp(56), dp(8) + bars.right, 0)
                requestLayout(); insets
            }
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitOverlays(this) }
        }
        setContentView(root)
        CollectJob.schedule(this)
        reload()
        loaded = true
    }

    // ---------------------------------------------------------------------------------------------
    // Layout of the overlays

    private fun fitOverlays(root: ViewGroup) {
        val barBottom = (controls.layoutParams as FrameLayout.LayoutParams).bottomMargin + controls.height
        hud.topInset = topBar.bottom.toFloat(); hud.bottomInset = barBottom.toFloat()
        val lp = sheet.layoutParams as FrameLayout.LayoutParams
        val height = (root.height * 0.62f).toInt()
        if (lp.height != height || lp.bottomMargin != barBottom) {
            lp.height = height; lp.bottomMargin = barBottom; sheet.layoutParams = lp
            sheet.translationY = if (sheetOpen) 0f else (height + barBottom).toFloat()
        }
    }

    /** Pull the grip up to open the playlist, down to close it; a tap toggles. */
    private fun attachGrip(grip: View) {
        var startY = 0f; var startTranslation = 0f; var moved = false
        val open = { want: Boolean -> setSheet(want) }
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = e.rawY; startTranslation = sheet.translationY; moved = false; sheet.visibility = View.VISIBLE }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(e.rawY - startY) > dp(6)) moved = true
                    val closed = sheet.height + (controls.height + dp(4)).toFloat()
                    sheet.translationY = (startTranslation + e.rawY - startY).coerceIn(0f, closed)
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) open(!sheetOpen)
                    else open(sheet.translationY < sheet.height * 0.5f || (startY - e.rawY > dp(60)))
                }
                MotionEvent.ACTION_CANCEL -> open(sheetOpen)
            }
            true
        }
    }

    private fun setSheet(open: Boolean) {
        sheetOpen = open
        sheet.visibility = View.VISIBLE
        val closed = (sheet.height + (controls.height + dp(4))).toFloat()
        sheet.animate().translationY(if (open) 0f else closed).setDuration(180).withEndAction {
            if (!open) sheet.visibility = View.INVISIBLE
        }.start()
        if (open && selected >= 0) rows.indexOfFirst { it is Row.Item && it.index == selected }.let { if (it >= 0) list.setSelection(it) }
    }

    private fun sizePip() {
        (pip.layoutParams as FrameLayout.LayoutParams).width = dp(if (pipBig) PIP_BIG else PIP_SMALL)
        pip.requestLayout()
    }

    // ---------------------------------------------------------------------------------------------
    // Data and choices

    /** Reads everything again (after collecting, or returning from another screen), keeping the place. */
    private fun reload() {
        registry = settings.registry
        val here = lastWall
        allChunks = Timeline.load(settings.store)
        loadAppIndex()
        refresh(keepPlace = here != 0L, wall = here)
    }

    private fun accountMatches(device: String) = when (selAccount) {
        "" -> true
        NO_ACCOUNT -> registry.accountOf(device) == null
        else -> registry.accountOf(device) == selAccount
    }

    private fun carKey(c: Timeline.Chunk) = registry.carFor(c.device, c.session)?.let { car -> "${registry.accountOf(c.device)}/${car.id}" }.orEmpty()

    private fun phoneName(id: String) = registry.device(id).label.ifEmpty { id.take(8) }

    /** Fills the choosers from what is collected, applies them, and rebuilds the playlist and timeline. */
    private fun refresh(keepPlace: Boolean, wall: Long = lastWall) {
        filtering = true
        val present = allChunks.map { it.device }.distinct()
        accountChoices = listOf(ALL_ACCOUNTS) + registry.accountNames().filter { a -> present.any { registry.accountOf(it) == a } } +
            (if (present.any { registry.accountOf(it) == null }) listOf(NO_ACCOUNT) else emptyList())
        if (selAccount.isNotEmpty() && selAccount !in accountChoices) selAccount = ""
        accountSpinner.adapter = spinnerAdapter(accountChoices)
        accountSpinner.setSelection(accountChoices.indexOf(selAccount.ifEmpty { ALL_ACCOUNTS }).coerceAtLeast(0))

        val devices = present.filter(::accountMatches)
        if (selDevice !in devices) selDevice = ""
        deviceChoices = listOf("") + devices
        deviceSpinner.adapter = spinnerAdapter(listOf(ALL_PHONES) + devices.map(::phoneName))
        deviceSpinner.setSelection(deviceChoices.indexOf(selDevice).coerceAtLeast(0))

        val inScope = allChunks.filter { accountMatches(it.device) && (selDevice.isEmpty() || it.device == selDevice) }
        val cars = inScope.map(::carKey).filter { it.isNotEmpty() }.distinct()
        if (selCar !in cars) selCar = ""
        carChoices = listOf("") + cars
        carSpinner.adapter = spinnerAdapter(listOf(ALL_CARS) + cars.map { key ->
            val (account, id) = key.split("/", limit = 2)
            (registry.car(account, id)?.name ?: id) + if (selAccount.isEmpty()) " ($account)" else ""
        })
        carSpinner.setSelection(carChoices.indexOf(selCar).coerceAtLeast(0))
        filtering = false

        player?.release(); player = null
        selected = -1; sent.clear(); scene.clearTracks(); pipShown = null; pip.visibility = View.GONE
        chunks = inScope.filter { selCar.isEmpty() || carKey(it) == selCar }
        rebuildPlaylist()
        if (chunks.isEmpty()) { nowPlaying.text = "Nothing recorded for this choice"; return }
        val at = if (keepPlace && wall != 0L) wall else chunks.last().startUtcMs
        timeline.playhead = at
        Timeline.locate(chunks, at)?.let { (i, s) -> ensure()?.jump(i, s) }
    }

    private fun spinnerAdapter(items: List<String>) = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)

    /** Reads which apps were in front in every chunk, once, off the screen thread. */
    private fun loadAppIndex() {
        val snapshot = allChunks
        Thread {
            val byChunk = HashMap<String, List<String>>(); val names = HashMap<String, String>()
            for (c in snapshot) {
                byChunk[c.dir.path] = AppLog.active(c.dir)
                if (c.dir.path !in byChunk || names.size < 400) AppLog.labels(c.dir).forEach { (k, v) -> names.putIfAbsent(k, v) }
            }
            appsByChunk = byChunk; appNames = names
            runOnUiThread { if (!isDestroyed) { rebuildPlaylist() } }
        }.start()
    }

    private fun appName(pkg: String) = AppLog.name(pkg, appNames)

    private fun rebuildPlaylist() {
        // Chips: the apps seen in what is shown, most often in front first.
        val counts = HashMap<String, Int>()
        for (c in chunks) appsByChunk[c.dir.path]?.forEach { counts.merge(it, 1, Int::plus) }
        if (appFilter.isNotEmpty() && appFilter !in counts) appFilter = ""
        chips.removeAllViews()
        fun chip(label: String, pkg: String) = TextView(this).apply {
            text = label; textSize = 13f; setPadding(dp(10), dp(5), dp(10), dp(5))
            val on = appFilter == pkg
            setTextColor(if (on) Color.WHITE else Color.BLACK)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(if (on) Color.rgb(255, 140, 0) else Color.argb(255, 228, 228, 228)) }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), 0, dp(3), 0) }
            setOnClickListener { appFilter = pkg; rebuildPlaylist() }
        }
        chips.addView(chip("All apps", ""))
        counts.entries.sortedByDescending { it.value }.take(30).forEach { chips.addView(chip("${appName(it.key)}  ${it.value}", it.key)) }

        val shown = if (appFilter.isEmpty()) chunks else chunks.filter { appsByChunk[it.dir.path]?.contains(appFilter) == true }
        rows = buildRows(shown)
        (list.adapter as ArrayAdapter<Row>).apply { clear(); addAll(rows) }
        timeline.spans = chunks.map { longArrayOf(it.startUtcMs, it.endUtcMs) }
        timeline.marks = if (appFilter.isEmpty()) emptyList() else shown.map { longArrayOf(it.startUtcMs, it.endUtcMs) }
    }

    private fun buildRows(shown: List<Timeline.Chunk>): List<Row> {
        val zone = ZoneId.systemDefault()
        val day = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())
        val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault())
        val out = ArrayList<Row>()
        for (d in Timeline.group(shown, zone)) {
            out += Row.Day(day.format(d.date))
            for (h in d.hours) {
                out += Row.Hour("%02d:00  (%d chunks)".format(h.hour, h.chunks.size))
                for (c in h.chunks) out += Row.Item(chunks.indexOf(c), clock.format(Instant.ofEpochMilli(c.startUtcMs).atZone(zone)),
                    "${c.durationMs / 1000} s", appsByChunk[c.dir.path].orEmpty().map(::appName))
            }
        }
        return out
    }

    private fun adapter() = object : ArrayAdapter<Row>(this, 0, ArrayList<Row>()) {
        override fun getViewTypeCount() = 3
        override fun getItemViewType(position: Int) = when (rows[position]) { is Row.Day -> 0; is Row.Hour -> 1; else -> 2 }
        override fun isEnabled(position: Int) = rows[position] is Row.Item
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val tv = (convert as? TextView) ?: TextView(context)
            when (val r = rows[position]) {
                is Row.Day -> { tv.text = r.text; tv.textSize = 16f; tv.setTypeface(null, Typeface.BOLD); tv.setPadding(dp(12), dp(8), dp(12), dp(2)); tv.setBackgroundColor(Color.argb(255, 225, 230, 240)) }
                is Row.Hour -> { tv.text = r.text; tv.textSize = 13f; tv.setTypeface(null, Typeface.BOLD); tv.setPadding(dp(20), dp(5), dp(12), dp(2)); tv.setBackgroundColor(Color.argb(255, 238, 240, 246)) }
                is Row.Item -> {
                    val text = SpannableStringBuilder((if (r.index == selected) "▶ " else "   ") + r.time + "   " + r.length)
                    if (r.apps.isNotEmpty()) {
                        val from = text.length
                        text.append("   ").append(r.apps.take(3).joinToString("  ") { "⚑ $it" }).append(if (r.apps.size > 3) "  +${r.apps.size - 3}" else "")
                        text.setSpan(ForegroundColorSpan(Color.rgb(200, 100, 0)), from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    text.setSpan(StyleSpan(Typeface.BOLD), 0, minOf(text.length, 12), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    tv.text = text; tv.textSize = 14f; tv.setTypeface(null, Typeface.NORMAL)
                    tv.setPadding(dp(24), dp(9), dp(8), dp(9)); tv.setBackgroundColor(if (r.index == selected) Color.argb(255, 255, 235, 200) else Color.TRANSPARENT)
                }
            }
            return tv
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Playing

    private fun ensure(): Player? {
        if (chunks.isEmpty()) return null
        return player ?: Player(chunks, this).also { player = it; it.mode = mode; it.speed = speeds[speedAt] }
    }

    private fun play(index: Int) { ensure()?.play(index); setSheet(false) }

    private fun togglePlay() {
        val p = ensure() ?: return
        if (p.isPlaying) p.pause() else p.play(-1)
    }

    /** A moment chosen on the timeline: go to the nearest recorded one, playing or not as before. */
    private fun seekTo(utcMs: Long) {
        val (i, s) = Timeline.locate(chunks, utcMs) ?: return
        ensure()?.jump(i, s)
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

    private fun showMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        listOf("Collect now", "Accounts and cars", "Share pairing key", "Sessions and reports", "Collection status").forEachIndexed { i, t -> menu.menu.add(0, i, i, t) }
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                0 -> collectNow()
                1 -> startActivity(Intent(this, AccountsActivity::class.java))
                2 -> sharePublicKey()
                3 -> startActivity(Intent(this, MainActivity::class.java))
                else -> android.app.AlertDialog.Builder(this).setMessage(
                    (if (settings.configured) "Relay configured.\n" else "Relay not configured: set it up from the laptop (tools/setup_admin.py).\n") + settings.lastRun)
                    .setPositiveButton("OK", null).show()
            }
            true
        }
        menu.show()
    }

    private fun collectNow() {
        Toast.makeText(this, "Collecting…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = Work.collect(this)
            runOnUiThread { if (!isDestroyed) { Toast.makeText(this, result, Toast.LENGTH_LONG).show(); reload() } }
        }.start()
    }

    private fun sharePublicKey() {
        Thread {
            val pem = AdminKey.pem()
            runOnUiThread {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, pem)
                    .putExtra(Intent.EXTRA_SUBJECT, "Indiag admin public key"), "Share public key"))
            }
        }.start()
    }

    // Called on the player's thread.
    override fun onPosition(data: ChunkData, index: Int, seconds: Double, playing: Boolean) {
        val chunk = chunks.getOrNull(index) ?: return
        val wall = Timeline.wall(chunk, seconds)
        lastWall = wall
        val (hz, power) = data.spectrum(seconds)
        val frame = data.frameAt(seconds)
        scene.origin = player?.origin
        if (sent.add(index) && data.fixes.size >= 2) {
            scene.setTrack(index, DoubleArray(data.frames.size) { data.frames[it].east ?: 0.0 }, DoubleArray(data.frames.size) { data.frames[it].north ?: 0.0 })
        }
        if (frame != null) {
            scene.pose = Scene.Pose(frame.east ?: 0.0, frame.north ?: 0.0, frame.headingDeg, frame.rollDeg, frame.pitchDeg,
                (frame.bump[2] * 0.012).coerceIn(-0.12, 0.12), frame.speedMps ?: 0.0)
        }
        val car = registry.carFor(chunk.device, chunk.session)
        val labels = ArrayList<HudView.Label>()
        if (car != null && hz > 0) {
            val freqs = DoubleArray(power.size) { it * hz }
            val found = Analysis.peaks(Analysis.Spectrum(freqs, power), count = 6, prominence = 4.0, lowest = 3.0)
            val rpm = Equipment.bestRpm(car, frame?.speedMps, found.map { it.freq }, hz)
            val sources = Equipment.sources(car, frame?.speedMps, rpm)
            for (p in found) Equipment.match(p.freq, sources, hz).firstOrNull()?.let { labels += HudView.Label(p.freq, it.source.part.substringBefore(" (").substringBefore(":").take(30)) }
        }
        val note = listOfNotNull(if (player?.origin == null) "No location: no map" else null,
            if (car != null) "Car: ${car.name}" else "No car for this session: part names need one (Accounts and cars)").joinToString("\n")
        val app = data.appNameAt(wall)
        val shot = data.snapshotAt(wall)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (selected != index) { selected = index; list.invalidateViews() }
            hud.show(frame, hz, power, note, labels)
            playPause.text = if (playing) "Pause" else "Play"
            timeline.playhead = wall
            nowPlaying.text = "%s   %s   %s".format(
                DateTimeFormatter.ofPattern("EEE d MMM  HH:mm:ss", Locale.getDefault()).format(Instant.ofEpochMilli(wall).atZone(ZoneId.systemDefault())),
                app?.let { "· $it" } ?: "", phoneName(chunk.device))
            showPip(shot, app, wall)
        }
    }

    /** The last screenshot, and beside it what the log said was in front, so the two can be compared. */
    private fun showPip(shot: ChunkData.Snapshot?, app: String?, wall: Long) {
        if (shot == null && app == null) { pip.visibility = View.GONE; return }
        pip.visibility = View.VISIBLE
        if (shot == null) { pipImage.visibility = View.GONE }
        else {
            pipImage.visibility = View.VISIBLE
            if (pipShown !== shot.bitmap) { pipImage.setImageBitmap(shot.bitmap); pipShown = shot.bitmap }
        }
        val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault())
        pipText.text = buildString {
            append("Log: ").append(app ?: "—")
            if (shot != null) {
                append("\nShot ").append(clock.format(Instant.ofEpochMilli(shot.utcMs).atZone(ZoneId.systemDefault())))
                append(" (").append((wall - shot.utcMs) / 1000).append(" s ago), logged then: ").append(shot.loggedApp)
            } else append("\nNo screenshot")
        }
    }

    override fun onFinished() = runOnUiThread { playPause.text = "Play" }

    override fun onResume() { super.onResume(); surface.onResume(); if (loaded) reload() }

    override fun onPause() { surface.onPause(); super.onPause() }

    override fun onStop() { super.onStop(); player?.pause() }

    override fun onDestroy() { super.onDestroy(); player?.release() }

    companion object {
        private const val ALL_ACCOUNTS = "All accounts"
        private const val NO_ACCOUNT = "Not in an account"
        private const val ALL_PHONES = "All phones"
        private const val ALL_CARS = "All cars"
        private const val PIP_SMALL = 120
        private const val PIP_BIG = 240
    }
}
