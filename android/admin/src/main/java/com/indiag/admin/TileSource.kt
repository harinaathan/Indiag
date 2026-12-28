package com.indiag.admin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan
import kotlin.math.cos

/**
 * Web Mercator map tiles, fetched on demand and kept on disk, so a route already driven shows
 * again with no network. Follows the OpenStreetMap tile policy: a few requests at a time, cached,
 * and a User-Agent that names the app (nothing about its owner). The tile server learns which
 * places are viewed; the recordings themselves are never sent.
 */
class TileSource(private val cache: File, private val template: String = DEFAULT_TEMPLATE) {
    data class Key(val z: Int, val x: Int, val y: Int)

    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "indiag-tiles").apply { isDaemon = true } }
    private val asked = ConcurrentHashMap<Key, Long>()
    private val done = ConcurrentLinkedQueue<Pair<Key, Bitmap>>()

    /** Starts loading [key] unless it was asked for recently. */
    fun request(key: Key) {
        val now = System.currentTimeMillis()
        val before = asked.putIfAbsent(key, now)
        if (before != null && now - before < RETRY_MS) return
        asked[key] = now
        pool.execute { load(key) }
    }

    /** Tiles that have arrived since the last call. */
    fun arrived(): List<Pair<Key, Bitmap>> = generateSequence { done.poll() }.toList()

    /** Forget everything asked for, after the GL context was lost and every texture with it. */
    fun reset() { asked.clear() }

    /** Allows [key] to be asked for again, after its texture was dropped. */
    fun forget(key: Key) { asked.remove(key) }

    private fun load(key: Key) {
        val file = File(cache, "${key.z}/${key.x}/${key.y}.png")
        try {
            val bitmap = file.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) } ?: download(key, file)
            if (bitmap != null) done.add(key to bitmap)
        } catch (_: Exception) {
            // Offline or refused: the ground stays plain and the tile is asked for again later.
        }
    }

    private fun download(key: Key, file: File): Bitmap? {
        val url = URL(template.replace("{z}", "${key.z}").replace("{x}", "${key.x}").replace("{y}", "${key.y}"))
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("User-Agent", "IndiagAdmin/0.1 (vehicle diagnostics viewer)")
        }
        try {
            if (connection.responseCode != 200) return null
            val bytes = connection.inputStream.use { it.readBytes() }
            file.parentFile!!.mkdirs()
            file.writeBytes(bytes)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val DEFAULT_TEMPLATE = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
        private const val RETRY_MS = 60_000L

        fun tileX(lon: Double, z: Int) = floor((lon + 180) / 360 * (1 shl z)).toInt()
        fun tileY(lat: Double, z: Int): Int {
            val r = lat * PI / 180
            return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * (1 shl z)).toInt()
        }
        /** Longitude of a tile's west edge. */
        fun lon(x: Int, z: Int) = x.toDouble() / (1 shl z) * 360 - 180
        /** Latitude of a tile's north edge. */
        fun lat(y: Int, z: Int) = atan(sinh(PI * (1 - 2.0 * y / (1 shl z)))) * 180 / PI
    }
}
