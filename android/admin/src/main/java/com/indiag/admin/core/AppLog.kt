package com.indiag.admin.core

import java.io.File
import java.io.RandomAccessFile

/** What the sensor phone logged about apps in one chunk: which was in front, what the apps are called, and screen snapshots. */
object AppLog {
    /** Rows with every column present, empty values allowed (a half-written last row has too few columns). */
    private fun rows(file: File): List<Map<String, String>> {
        if (!file.isFile) return emptyList()
        val lines = file.readLines().filter { it.isNotEmpty() }
        val header = lines.firstOrNull()?.split(",") ?: return emptyList()
        return lines.drop(1).map { it.split(",") }.filter { it.size == header.size }.map { header.zip(it).toMap() }
    }

    /** [pkg] came to the front at [utcMs]; [rule] is the pause rule that silenced the audio, or empty. */
    class Event(val utcMs: Long, val pkg: String, val rule: String)

    /** A screenshot taken at [utcMs], stored at [offset] in screens.bin; [pkg] is what the log said was in front then. */
    class Shot(val utcMs: Long, val offset: Long, val length: Int, val pkg: String)

    fun events(chunk: File): List<Event> = rows(File(chunk, "apps.csv")).mapNotNull {
        val t = it["utc_ms"]?.toLongOrNull() ?: return@mapNotNull null
        Event(t, it["package"].orEmpty(), it["rule"].orEmpty())
    }.sortedBy { it.utcMs }

    fun labels(chunk: File): Map<String, String> =
        rows(File(chunk, "installed.csv")).mapNotNull { r -> r["package"]?.let { it to r["label"].orEmpty() } }.toMap()

    fun shots(chunk: File): List<Shot> = rows(File(chunk, "screens.csv")).mapNotNull {
        Shot(it["utc_ms"]?.toLongOrNull() ?: return@mapNotNull null, it["offset"]?.toLongOrNull() ?: return@mapNotNull null,
            it["length"]?.toIntOrNull() ?: return@mapNotNull null, it["package"].orEmpty())
    }.sortedBy { it.utcMs }

    /** JPEG bytes of one snapshot, or null if the file is shorter than the index says. */
    fun jpeg(chunk: File, shot: Shot): ByteArray? {
        val file = File(chunk, "screens.bin")
        if (!file.isFile || shot.offset + shot.length > file.length()) return null
        return RandomAccessFile(file, "r").use { raf -> ByteArray(shot.length).also { raf.seek(shot.offset); raf.readFully(it) } }
    }

    /** The event in force at [utcMs]: the last one at or before it. */
    fun at(events: List<Event>, utcMs: Long): Event? = events.lastOrNull { it.utcMs <= utcMs }

    /** The last snapshot taken at or before [utcMs]. */
    fun shotAt(shots: List<Shot>, utcMs: Long): Shot? = shots.lastOrNull { it.utcMs <= utcMs }

    /** A readable name: the installed label if known, else the package's last part, else a plain name for pseudo-apps. */
    fun name(pkg: String, labels: Map<String, String>): String = when {
        pkg.isEmpty() -> "unknown"
        pkg == "screen.off" -> "Screen off"
        pkg == "screen.on" -> "Screen on"
        else -> labels[pkg]?.takeIf { it.isNotBlank() } ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    /** Apps in front at any time in a chunk (including the one in front at its start), without the screen pseudo-apps. */
    fun active(chunk: File): List<String> = events(chunk).map { it.pkg }.filter { !it.startsWith("screen.") && it.isNotEmpty() }.distinct()
}
