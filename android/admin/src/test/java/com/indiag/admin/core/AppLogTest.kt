package com.indiag.admin.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class AppLogTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun readsTheAppLogNamesAndSnapshots() {
        val dir = folder.newFolder("c")
        File(dir, "apps.csv").writeText("elapsed_ns,utc_ms,package,rule\n5,1000,com.maps.app,\n6,2500,com.whatsapp,com.whatsapp\n7,4000,screen.off,\n9,\n")
        File(dir, "installed.csv").writeText("package,label\ncom.maps.app,Maps\ncom.whatsapp,WhatsApp\n")
        File(dir, "screens.csv").writeText("elapsed_ns,utc_ms,offset,length,package\n1,1500,0,3,com.maps.app\n2,3000,3,2,com.whatsapp\n")
        File(dir, "screens.bin").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        val events = AppLog.events(dir)
        assertEquals(3, events.size)                                  // the half-written row is dropped
        assertEquals("com.whatsapp", AppLog.at(events, 3000)!!.pkg)
        assertEquals("com.whatsapp", AppLog.at(events, 3000)!!.rule)
        assertNull(AppLog.at(events, 500))
        val labels = AppLog.labels(dir)
        assertEquals("WhatsApp", AppLog.name("com.whatsapp", labels))
        assertEquals("Foo", AppLog.name("org.x.foo", labels))
        assertEquals("Screen off", AppLog.name("screen.off", labels))
        val shots = AppLog.shots(dir)
        assertEquals(1500L, AppLog.shotAt(shots, 2999)!!.utcMs)
        assertEquals(listOf<Byte>(4, 5), AppLog.jpeg(dir, shots[1])!!.toList())
        assertNull(AppLog.jpeg(dir, AppLog.Shot(0, 4, 9, "")))        // longer than the file
        assertEquals(listOf("com.maps.app", "com.whatsapp"), AppLog.active(dir))
    }

    private fun chunk(start: Long, seconds: Int) = Timeline.Chunk("d", "s", "0", File("."), start, seconds * 1000L, null)

    @Test fun aSeekLandsOnTheNearestRecordedMoment() {
        val chunks = listOf(chunk(0, 60), chunk(120_000, 60), chunk(1_000_000, 60))
        assertEquals(0 to 30.0, Timeline.locate(chunks, 30_000))
        assertEquals(1 to 10.0, Timeline.locate(chunks, 130_000))
        // In a gap: the nearer edge, the end of the chunk before or the start of the one after.
        assertEquals(0 to 59.0, Timeline.locate(chunks, 70_000))      // 10 s after chunk 0, 50 s before chunk 1
        assertEquals(1 to 0.0, Timeline.locate(chunks, 100_000))
        assertEquals(2 to 0.0, Timeline.locate(chunks, 900_000))
        assertEquals(0 to 0.0, Timeline.locate(chunks, -500))         // before everything
        assertEquals(2 to 59.0, Timeline.locate(chunks, 5_000_000))   // after everything
        assertNull(Timeline.locate(emptyList(), 1))
    }
}
