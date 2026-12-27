package com.indiag.sensor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarGateTest {
    private val car = "AA:BB:CC:DD:EE:FF"
    private fun gate() = CarGate(graceMs = 100).apply { cars = setOf(car) }

    @Test fun recordsOnlyForTheConfiguredCar() {
        val gate = gate()
        gate.connection("11:22:33:44:55:66", true, 0)
        assertFalse(gate.shouldRecord(0))
        gate.connection(car.lowercase(), true, 0)
        assertTrue(gate.shouldRecord(0))
    }

    @Test fun rideThroughAShortDropout() {
        val gate = gate()
        gate.connection(car, true, 0)
        gate.connection(car, false, 10)
        assertTrue(gate.shouldRecord(109))
        assertFalse(gate.shouldRecord(110))
    }

    @Test fun nothingRecordsWithoutAConfiguredCar() {
        val gate = CarGate()
        gate.connection(car, true, 0)
        assertFalse(gate.shouldRecord(0))
    }
}
