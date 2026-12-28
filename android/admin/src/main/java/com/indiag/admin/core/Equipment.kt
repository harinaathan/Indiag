package com.indiag.admin.core

import kotlin.math.abs
import kotlin.math.max

/**
 * What in the car could produce a vibration or sound at a given frequency, from the car's profile
 * and how fast it was going. These are candidates to inspect, not diagnoses: several parts can
 * share a frequency, and the matches use rotation speeds worked out from the profile (and, for the
 * engine, from a speed that is itself an assumption).
 */
object Equipment {
    /** A part (or family of parts) and the frequency it would produce. [hz] is 0 for a band. */
    class Source(val part: String, val hz: Double, val note: String, val low: Double = hz, val high: Double = hz) {
        val isBand get() = high > low
    }

    /** Engine speeds worth trying: idle when stopped; each gear's speed when moving, if the profile has the ratios. */
    fun engineRpms(car: Car, speedMps: Double?): List<Pair<String, Double>> {
        val out = ArrayList<Pair<String, Double>>()
        if (speedMps == null || speedMps < 0.5) {
            car.idleRpm?.let { out += "idle" to it }
            car.idleRpmAcOn?.let { out += "idle, A/C on" to it }
            return out
        }
        val wheel = car.tyreCircumference?.let { speedMps / it } ?: return out
        val final = car.finalDrive ?: return out
        car.gearRatios.forEachIndexed { i, ratio -> out += "gear ${i + 1}" to wheel * final * ratio * 60 }
        return out
    }

    /** Every source the profile can account for. [rpm] is one engine speed hypothesis, or null. */
    fun sources(car: Car, speedMps: Double?, rpm: Double?): List<Source> {
        val out = ArrayList<Source>()
        val cylinders = car.cylinders
        if (rpm != null) {
            val crank = rpm / 60
            out += Source("camshaft, valvetrain, injectors", 0.5 * crank, "half engine speed: uneven combustion between cylinders")
            out += Source("crankshaft, flywheel, clutch, pulleys", crank, "engine speed: imbalance")
            if (cylinders != null && cylinders > 0) {
                val firing = cylinders / 2.0 * crank
                out += Source("combustion pulses (engine mounts, exhaust)", firing, "firing frequency: a strong level here points at mounts or exhaust contact")
                out += Source("combustion, second harmonic", 2 * firing, "twice the firing frequency")
            }
            out += Source("accessory drive (alternator, pump, A/C)", 2 * crank, "belt-driven parts run at a multiple of engine speed; the ratio is not in the profile")
        }
        val wheel = speedMps?.takeIf { it > 0.5 }?.let { v -> car.tyreCircumference?.let { v / it } }
        if (wheel != null) {
            out += Source("wheel and tyre: imbalance, bent rim", wheel, "once per wheel turn")
            out += Source("tyre or brake disc out of round, hub bearing", 2 * wheel, "twice per wheel turn")
            when (car.drive.uppercase()) {
                "FWD" -> out += Source("front driveshafts and CV joints", 3 * wheel, "tripod joints act three times per turn; worn joints shudder under load")
                "RWD", "AWD" -> {
                    val prop = wheel * (car.finalDrive ?: 1.0)
                    out += Source("propeller shaft, centre bearing", prop, "once per shaft turn")
                    out += Source("propeller shaft universal joints", 2 * prop, "twice per shaft turn")
                    out += Source("differential pinion", prop, "pinion turns at propeller shaft speed")
                }
            }
        }
        // Fixed bands, which do not move with speed.
        out += Source("engine rocking on its mounts", 14.0, "rigid-body mode; worn or broken mounts lower and amplify it", 8.0, 20.0)
        out += Source("wheel hop: tyres, dampers, bushes", 13.0, "unsprung mass bouncing on the springs", 10.0, 16.0)
        out += Source("body, steering wheel or seat shake", 25.0, "structure resonances, often after a repair or with loose parts", 18.0, 35.0)
        return out
    }

    /** A source that explains [freq], with how far off it is, closest first. */
    class Match(val source: Source, val offsetHz: Double)

    fun match(freq: Double, sources: List<Source>, resolution: Double): List<Match> {
        val tolerance = max(resolution, 0.03 * freq)
        return sources.mapNotNull { s ->
            val off = if (s.isBand) (if (freq in s.low..s.high) 0.0 else Double.NaN) else abs(freq - s.hz)
            if (!off.isNaN() && off <= tolerance) Match(s, off) else null
        }.sortedBy { it.offsetHz }
    }

    private fun isEngineOrder(s: Source) = s.part.startsWith("camshaft") || s.part.startsWith("crankshaft") || s.part.startsWith("combustion")

    /**
     * The engine speed that explains the most of the given peaks, trying each [rpms] hypothesis
     * (or, with none, treating each strong peak as the firing frequency). Returns null if none explains any.
     */
    fun bestRpm(car: Car, speedMps: Double?, peaks: List<Double>, resolution: Double): Double? {
        val cylinders = car.cylinders?.takeIf { it > 0 } ?: return null
        val hypotheses = engineRpms(car, speedMps).map { it.second }.ifEmpty {
            peaks.filter { it > 15 }.take(3).map { it / (cylinders / 2.0) * 60 }
        }
        return hypotheses.maxByOrNull { rpm ->
            val s = sources(car, speedMps, rpm).filter { isEngineOrder(it) }
            peaks.count { match(it, s, resolution).isNotEmpty() }
        }?.takeIf { rpm ->
            val s = sources(car, speedMps, rpm)
            peaks.any { match(it, s.filter { x -> !x.isBand }, resolution).isNotEmpty() }
        }
    }
}
