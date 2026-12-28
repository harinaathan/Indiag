package com.indiag.admin

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import com.indiag.admin.core.Timeline
import kotlin.math.max
import kotlin.math.min

/**
 * Plays a list of chunks one after another without gaps. Positions are (chunk index, seconds in
 * chunk). Everything the screen calls is safe from the main thread; loading and writing happen on one worker.
 */
class Player(private val chunks: List<Timeline.Chunk>, private val listener: Listener) {
    interface Listener {
        /** Called from the worker at about 20 Hz while something is loaded. */
        fun onPosition(data: ChunkData, index: Int, seconds: Double, playing: Boolean)
        fun onFinished()
    }

    @Volatile var mode = ChunkData.Mode.PLAIN
    @Volatile var gain = 1.0
    @Volatile var speed = 1.0
        set(value) { field = value; track?.let { runCatching { it.playbackParams = PlaybackParams().setSpeed(value.toFloat()).setPitch(1f) } } }

    private val lock = Object()
    private var index = 0
    private var offset = 0.0
    private var playing = false
    private var quit = false
    private var seekPending = true
    private var track: AudioTrack? = null
    private var trackRate = 0
    /** Latitude and longitude of the first location fix seen, the origin of every chunk's east/north. */
    @Volatile var origin: Pair<Double, Double>? = null
        private set
    private val cache = HashMap<Int, ChunkData>()
    private val worker = Thread(::run, "indiag-player").apply { isDaemon = true; start() }

    val count get() = chunks.size
    val isPlaying get() = synchronized(lock) { playing }
    val current get() = synchronized(lock) { index }

    fun play(at: Int = -1, seconds: Double = 0.0) = synchronized(lock) {
        if (at in chunks.indices) { index = at; offset = max(seconds, 0.0); seekPending = true }
        playing = true
        lock.notifyAll()
    }

    fun pause() = synchronized(lock) { playing = false; lock.notifyAll() }

    fun stop() = synchronized(lock) { playing = false; offset = 0.0; seekPending = true; lock.notifyAll() }

    /** Rebuild the sound at the current place, after the mode or gain changed. */
    fun refresh() = synchronized(lock) { seekPending = true; lock.notifyAll() }

    fun next() = jumpChunk(+1)
    fun previous() = jumpChunk(-1)

    private fun jumpChunk(by: Int) = synchronized(lock) {
        index = (index + by).coerceIn(0, chunks.size - 1); offset = 0.0; seekPending = true; lock.notifyAll()
    }

    /** Move by [seconds] across chunk boundaries (negative to go back). */
    fun skip(seconds: Double) = synchronized(lock) {
        var t = offset + seconds
        var i = index
        while (t < 0 && i > 0) { i--; t += dataLength(i) }
        while (i < chunks.size - 1 && t >= dataLength(i)) { t -= dataLength(i); i++ }
        index = i; offset = t.coerceAtLeast(0.0); seekPending = true; lock.notifyAll()
    }

    /** Moves to a place in a chunk without starting or stopping playback: for scrubbing while paused. */
    fun jump(at: Int, seconds: Double) = synchronized(lock) {
        if (at in chunks.indices) { index = at; offset = max(seconds, 0.0); seekPending = true; lock.notifyAll() }
    }

    fun seekTo(seconds: Double) = synchronized(lock) { offset = max(seconds, 0.0); seekPending = true; lock.notifyAll() }

    fun release() {
        synchronized(lock) { quit = true; lock.notifyAll() }
    }

    private fun dataLength(i: Int) = cache[i]?.seconds ?: (chunks[i].durationMs / 1000.0)

    private fun data(i: Int): ChunkData = synchronized(cache) {
        cache.getOrPut(i) {
            val began = System.nanoTime()
            val ref = references(chunks[i]).also { android.util.Log.i("IndiagLatency", "  orientation ${(System.nanoTime() - began) / 1_000_000} ms") }
            ChunkData(chunks[i], origin, ref).also {
                if (origin == null) origin = it.firstFix
                android.util.Log.i("IndiagLatency", "chunk ${chunks[i].dir.name} ready to render in ${(System.nanoTime() - began) / 1_000_000} ms")
            }
        }.also { cache.keys.filter { k -> k < i - 1 || k > i + 2 }.forEach(cache::remove) }
    }

    /** The rolling-minute orientation for a chunk, from it and the chunks either side. */
    private fun references(chunk: Timeline.Chunk): com.indiag.admin.core.Orientation.Track? {
        val all = chunk.dir.parentFile!!.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name }
        val at = all.indexOfFirst { it.name == chunk.name }
        return if (at < 0) null else com.indiag.admin.core.Orientation.forChunk(all, at)
    }

    private fun open(rate: Int): AudioTrack {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val buffer = max(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 2)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(format).setBufferSizeInBytes(buffer).setTransferMode(AudioTrack.MODE_STREAM).build()
            .also { track = it; trackRate = rate; runCatching { it.playbackParams = PlaybackParams().setSpeed(speed.toFloat()).setPitch(1f) } }
    }

    /** Where playback is, in chunk-relative seconds, from what the sound card has actually played. */
    private class Mark(val writtenAt: Long, val index: Int, val startFrame: Int)

    private fun run() {
        var marks = ArrayList<Mark>()
        var written = 0L
        var pcm = ShortArray(0)
        var cursor = 0
        var data: ChunkData? = null
        while (true) {
            val i: Int; val start: Double; val doSeek: Boolean; val go: Boolean
            synchronized(lock) {
                while (!quit && !playing && !seekPending) lock.wait(100)
                if (quit) { track?.release(); return }
                i = index; start = offset; doSeek = seekPending; go = playing
                seekPending = false
            }
            if (doSeek) {
                val d = try { data(i) } catch (e: Exception) { synchronized(lock) { playing = false }; continue }
                data = d
                pcm = d.pcm(mode, gain)
                cursor = (start * d.rate).toInt().coerceIn(0, max(pcm.size - 1, 0))
                // A fresh track every seek: its head position starts at 0, which the marks rely on.
                track?.release(); track = null
                open(d.rate)
                marks = arrayListOf(Mark(0, i, cursor)); written = 0
            }
            val d = data ?: continue
            val t = track ?: continue
            if (!go) {
                runCatching { t.pause() }
                report(t, marks, false)
                continue
            }
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
            if (cursor >= pcm.size) {
                // Gapless hand-over to the next chunk.
                val n = i + 1
                if (n >= chunks.size) {
                    // Let the buffer drain, then report the end.
                    while (t.playbackHeadPosition < written && !quit) { Thread.sleep(50); report(t, marks, true) }
                    synchronized(lock) { playing = false; index = 0; offset = 0.0; seekPending = true }
                    listener.onFinished()
                    continue
                }
                val nd = try { data(n) } catch (e: Exception) { synchronized(lock) { playing = false }; continue }
                if (nd.rate != d.rate) { synchronized(lock) { index = n; offset = 0.0; seekPending = true }; continue }
                synchronized(lock) { index = n; offset = 0.0 }
                data = nd; pcm = nd.pcm(mode, gain); cursor = 0
                marks.add(Mark(written, n, 0))
                if (marks.size > 4) marks.removeAt(0)
                // Warm the following chunk while this one plays.
                if (n + 1 < chunks.size) Thread { runCatching { data(n + 1) } }.start()
                continue
            }
            val block = min(d.rate / 10, pcm.size - cursor)
            val wrote = t.write(pcm, cursor, block)
            if (wrote > 0) { cursor += wrote; written += wrote }
            report(t, marks, true)
            synchronized(lock) { offset = cursor.toDouble() / d.rate }
        }
    }

    private fun report(t: AudioTrack, marks: List<Mark>, playing: Boolean) {
        val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        val mark = marks.lastOrNull { it.writtenAt <= head } ?: marks.firstOrNull() ?: return
        val shown = data(mark.index)
        listener.onPosition(shown, mark.index, (mark.startFrame + (head - mark.writtenAt)).coerceAtLeast(0).toDouble() / shown.rate, playing)
    }
}
