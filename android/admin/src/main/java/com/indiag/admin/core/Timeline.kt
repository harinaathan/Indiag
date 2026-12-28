package com.indiag.admin.core

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/** Every collected chunk in time order, grouped by local date and hour, ready for a player list. */
object Timeline {
    const val MAX_CHUNK_MS = 60_000L

    class Chunk(
        val device: String,
        val session: String,
        val name: String,
        val dir: File,
        val startUtcMs: Long,
        /** Audio length, or 0 for a chunk with no readable audio. */
        val durationMs: Long,
        /** The sensor clock at the chunk's start, to line the CSV rows up with the audio. */
        val startElapsedNs: Long?,
    ) {
        val endUtcMs get() = startUtcMs + durationMs
    }

    class Hour(val hour: Int, val chunks: List<Chunk>)
    class Day(val date: LocalDate, val hours: List<Hour>)

    fun load(store: SessionStore): List<Chunk> = store.sessions().flatMap { s ->
        s.dir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name }
            .mapNotNull { chunk(s, it) }
    }.sortedWith(compareBy({ it.startUtcMs }, { it.name }))

    private fun chunk(s: SessionStore.Session, dir: File): Chunk? {
        val meta = File(dir, "meta.json").takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        // Without a clock in the chunk, the session id is its start in milliseconds and chunks are a minute apart.
        val start = meta?.optLong("started_utc_ms", 0)?.takeIf { it > 0 }
            ?: (s.session.toLongOrNull()?.plus((dir.name.toLongOrNull() ?: 0) * MAX_CHUNK_MS))
            ?: return null
        val wav = File(dir, "audio.wav")
        val duration = if (wav.isFile) WavSamples.open(listOf(wav)).let { it.length * 1000L / it.sampleRate } else 0L
        return Chunk(s.device, s.session, dir.name, dir, start, duration,
            meta?.optLong("started_elapsed_ns", -1)?.takeIf { it >= 0 })
    }

    /**
     * Where to start playing for a wall-clock moment: the chunk that holds it and the offset in seconds, or, if
     * the moment falls in a gap (or outside the recordings), the nearest recorded moment. [chunks] must be in time order.
     */
    fun locate(chunks: List<Chunk>, utcMs: Long): Pair<Int, Double>? {
        if (chunks.isEmpty()) return null
        chunks.indexOfFirst { utcMs >= it.startUtcMs && utcMs < it.endUtcMs }.let { if (it >= 0) return it to (utcMs - chunks[it].startUtcMs) / 1000.0 }
        // In a gap: whichever recorded edge is nearer, the end of the chunk before or the start of the one after.
        val after = chunks.indexOfFirst { it.startUtcMs > utcMs }
        val before = if (after < 0) chunks.size - 1 else after - 1
        return when {
            after < 0 -> before to maxOf(chunks[before].durationMs / 1000.0 - 1.0, 0.0)
            before < 0 -> after to 0.0
            utcMs - chunks[before].endUtcMs <= chunks[after].startUtcMs - utcMs -> before to maxOf(chunks[before].durationMs / 1000.0 - 1.0, 0.0)
            else -> after to 0.0
        }
    }

    /** Wall-clock milliseconds for a position in a chunk. */
    fun wall(chunk: Chunk, seconds: Double) = chunk.startUtcMs + (seconds * 1000).toLong()

    fun group(chunks: List<Chunk>, zone: ZoneId = ZoneId.systemDefault()): List<Day> =
        chunks.sortedBy { it.startUtcMs }
            .groupBy { Instant.ofEpochMilli(it.startUtcMs).atZone(zone).toLocalDate() }
            .map { (date, inDay) ->
                Day(date, inDay.groupBy { Instant.ofEpochMilli(it.startUtcMs).atZone(zone).hour }
                    .map { (hour, list) -> Hour(hour, list) })
            }
}
