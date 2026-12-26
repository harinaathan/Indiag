package com.indiag.sensor

/**
 * Decides whether to record: only while a configured car device is connected, or for a short
 * grace period after it drops so that a dropout does not split a drive.
 * With no car configured nothing records (FR-04).
 */
class CarGate(private val graceMs: Long = 90_000) {
    var cars: Set<String> = emptySet()
    var forced = false
    private val connected = mutableSetOf<String>()
    private var lostAt: Long? = null

    fun connection(address: String, up: Boolean, nowMs: Long) {
        val address = address.uppercase()
        val had = inCar()
        if (up) connected += address else connected -= address
        if (inCar()) lostAt = null else if (had) lostAt = nowMs
    }

    private fun inCar() = connected.any { it in cars }

    fun shouldRecord(nowMs: Long) =
        forced || inCar() || lostAt?.let { nowMs - it < graceMs } == true
}
