package com.indiag.admin.core

import java.io.File
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RegistryEquipmentTest {
    @get:Rule val folder = TemporaryFolder()
    private fun registry() = Registry(File(folder.root, "registry.json"))

    @Test fun anAccountHasManyPhonesAndCarsAndEachSessionFindsItsCar() {
        val r = registry()
        assertTrue(r.addAccount("owner")); assertTrue(!r.addAccount("owner")); assertTrue(!r.addAccount("bad name"))
        r.putCar("owner", Car("car1", "Hatchback", cylinders = 3))
        r.assign("dev-a", "owner", "Galaxy M15", null)
        r.assign("dev-b", "owner", "Spare", null)
        // One car: every phone's sessions use it.
        assertEquals("car1", r.carFor("dev-a", "s1")?.id)
        r.putCar("owner", Car("car2", "Sedan", cylinders = 4))
        assertNull(r.carFor("dev-a", "s1"))                          // two cars, nothing chosen: no guess
        r.assign("dev-a", "owner", "Galaxy M15", "car2")
        assertEquals("car2", r.carFor("dev-a", "s1")?.id)            // the phone's usual car
        r.setSessionCar("dev-a", "s2", "car1")
        assertEquals("car1", r.carFor("dev-a", "s2")?.id)            // this session overrides
        assertEquals("car2", r.carFor("dev-a", "s1")?.id)
        // It survives a restart, and removing a car clears what pointed at it.
        val again = registry()
        assertEquals(listOf("dev-a", "dev-b"), again.devicesOf("owner").map { it.id })
        assertEquals("car1", again.carFor("dev-a", "s2")?.id)
        again.removeCar("owner", "car1")
        assertEquals("car2", again.carFor("dev-a", "s2")?.id)
        assertNull(again.carFor("unknown", "s"))
    }

    @Test fun tyreSizeGivesTheRollingCircumference() {
        val c = Car("c", "c", tyre = "195/55R16").tyreCircumference!!
        assertEquals(PI * (16 * 25.4 + 2 * 195 * 0.55) / 1000, c, 1e-9)
        assertNull(Car("c", "c", tyre = "big").tyreCircumference)
    }

    private val car = Car("c", "Test", cylinders = 4, idleRpm = 780.0, drive = "FWD", tyre = "195/55R16",
        gearRatios = listOf(3.6, 2.0, 1.3, 0.95, 0.75), finalDrive = 4.1)

    @Test fun idleSourcesAreEngineOrdersAndNamedParts() {
        val sources = Equipment.sources(car, 0.0, car.idleRpm)
        // 780 rpm: crank 13 Hz, firing (4 cyl) 26 Hz.
        val m = Equipment.match(26.0, sources, 0.3)
        assertTrue(m.first().source.part.startsWith("combustion pulses"))
        assertTrue(Equipment.match(13.0, sources, 0.3).any { it.source.part.startsWith("crankshaft") })
        assertTrue(Equipment.match(14.0, sources, 0.3).any { it.source.part.startsWith("engine rocking") })
        assertTrue(sources.none { it.part.startsWith("wheel and tyre") })   // stopped: no wheel frequencies
    }

    @Test fun movingAddsWheelAndDrivelineFromTheTyreAndDrive() {
        val v = 20.0                                                       // m/s
        val wheel = v / car.tyreCircumference!!
        val sources = Equipment.sources(car, v, null)
        assertEquals("wheel and tyre: imbalance, bent rim", Equipment.match(wheel, sources, 0.2).first().source.part)
        assertTrue(Equipment.match(3 * wheel, sources, 0.2).any { it.source.part.startsWith("front driveshafts") })
        val rwd = Equipment.sources(car.copy(drive = "RWD"), v, null)
        assertTrue(Equipment.match(2 * wheel * 4.1, rwd, 0.2).any { it.source.part.contains("universal") })
    }

    @Test fun theGearThatExplainsThePeaksIsChosen() {
        val v = 20.0
        val wheel = v / car.tyreCircumference!!
        val rpm4 = wheel * 4.1 * 0.95 * 60                                  // gear 4
        val firing = rpm4 / 60 * 2
        val best = Equipment.bestRpm(car, v, listOf(firing, rpm4 / 60), 0.3)!!
        assertEquals(rpm4, best, 1.0)
        assertNull(Equipment.bestRpm(car.copy(cylinders = null), v, listOf(firing), 0.3))
    }
}
