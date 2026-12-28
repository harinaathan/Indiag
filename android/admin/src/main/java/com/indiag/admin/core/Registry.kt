package com.indiag.admin.core

import java.io.File
import kotlin.math.PI
import org.json.JSONArray
import org.json.JSONObject

/**
 * One vehicle's details (the template in config/vehicle-profile.example.yaml, the parts the analysis
 * uses). Everything is optional; the analysis uses what is there. Kept only on this phone.
 */
data class Car(
    val id: String,
    val name: String,
    val cylinders: Int? = null,
    val displacementL: Double? = null,
    val fuel: String = "",
    val turbo: Boolean = false,
    val idleRpm: Double? = null,
    val idleRpmAcOn: Double? = null,
    /** FWD, RWD or AWD. */
    val drive: String = "",
    /** Overall ratio of each gear in the gearbox, first gear first. */
    val gearRatios: List<Double> = emptyList(),
    val finalDrive: Double? = null,
    /** As printed on the tyre, e.g. 195/55R16. */
    val tyre: String = "",
) {
    /** Rolling circumference in metres, from the tyre size, or null if it cannot be read. */
    val tyreCircumference: Double?
        get() {
            val m = Regex("(\\d{3})/(\\d{2})\\s*R\\s*(\\d{2})").find(tyre.uppercase()) ?: return null
            val (width, aspect, rim) = m.destructured
            val diameterMm = rim.toDouble() * 25.4 + 2 * width.toDouble() * aspect.toDouble() / 100
            return PI * diameterMm / 1000
        }

    fun toJson(): JSONObject = JSONObject().put("name", name)
        .putOpt("cylinders", cylinders).putOpt("displacement_l", displacementL).put("fuel", fuel).put("turbo", turbo)
        .putOpt("idle_rpm", idleRpm).putOpt("idle_rpm_ac_on", idleRpmAcOn).put("drive", drive)
        .put("gear_ratios", JSONArray(gearRatios)).putOpt("final_drive", finalDrive).put("tyre", tyre)

    companion object {
        fun fromJson(id: String, j: JSONObject) = Car(
            id, j.optString("name", id),
            if (j.has("cylinders")) j.getInt("cylinders") else null,
            if (j.has("displacement_l")) j.getDouble("displacement_l") else null,
            j.optString("fuel"), j.optBoolean("turbo"),
            if (j.has("idle_rpm")) j.getDouble("idle_rpm") else null,
            if (j.has("idle_rpm_ac_on")) j.getDouble("idle_rpm_ac_on") else null,
            j.optString("drive"),
            j.optJSONArray("gear_ratios")?.let { a -> (0 until a.length()).map { a.getDouble(it) } } ?: emptyList(),
            if (j.has("final_drive")) j.getDouble("final_drive") else null,
            j.optString("tyre"),
        )
    }
}

/**
 * Who the sensor phones belong to and which car each recording was made in. An account holds any
 * number of sensor phones and any number of cars. A session is processed with its car: one chosen for
 * that session, else the sensor phone's own car, else the account's only car. Stored as one JSON file.
 */
class Registry(private val file: File) {
    class Device(val id: String, var account: String?, var label: String, var car: String?)

    private val accounts = LinkedHashMap<String, LinkedHashMap<String, Car>>()
    private val devices = LinkedHashMap<String, Device>()
    private val sessions = HashMap<String, String>()

    init {
        if (file.isFile) runCatching {
            val j = JSONObject(file.readText())
            val a = j.optJSONObject("accounts") ?: JSONObject()
            for (name in a.keys()) {
                val cars = LinkedHashMap<String, Car>()
                val c = a.getJSONObject(name).optJSONObject("cars") ?: JSONObject()
                for (id in c.keys()) cars[id] = Car.fromJson(id, c.getJSONObject(id))
                accounts[name] = cars
            }
            val d = j.optJSONObject("devices") ?: JSONObject()
            for (id in d.keys()) d.getJSONObject(id).let {
                devices[id] = Device(id, it.optString("account").ifEmpty { null }, it.optString("label"), it.optString("car").ifEmpty { null })
            }
            val s = j.optJSONObject("sessions") ?: JSONObject()
            for (k in s.keys()) sessions[k] = s.getString(k)
        }
    }

    private fun save() {
        val j = JSONObject()
        j.put("accounts", JSONObject().also { a -> accounts.forEach { (n, cars) -> a.put(n, JSONObject().put("cars", JSONObject().also { c -> cars.forEach { (id, car) -> c.put(id, car.toJson()) } })) } })
        j.put("devices", JSONObject().also { d -> devices.forEach { (id, v) -> d.put(id, JSONObject().put("account", v.account ?: "").put("label", v.label).put("car", v.car ?: "")) } })
        j.put("sessions", JSONObject(sessions as Map<*, *>))
        // Written aside and moved into place, so a crash cannot leave half a registry.
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(j.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    fun accountNames(): List<String> = accounts.keys.toList()

    fun addAccount(name: String): Boolean {
        if (!NAME.matches(name) || name in accounts) return false
        accounts[name] = LinkedHashMap(); save(); return true
    }

    fun cars(account: String): List<Car> = accounts[account]?.values?.toList().orEmpty()

    fun car(account: String, id: String): Car? = accounts[account]?.get(id)

    /** Adds or replaces [car] in [account]. */
    fun putCar(account: String, car: Car): Boolean {
        val cars = accounts[account] ?: return false
        cars[car.id] = car; save(); return true
    }

    fun newCarId(account: String): String {
        var n = 1
        while (accounts[account]?.containsKey("car$n") == true) n++
        return "car$n"
    }

    fun removeCar(account: String, id: String) {
        accounts[account]?.remove(id)
        devices.values.filter { it.account == account && it.car == id }.forEach { it.car = null }
        sessions.entries.removeAll { it.value == "$account/$id" }
        save()
    }

    fun device(id: String): Device = devices.getOrPut(id) { Device(id, null, "", null) }

    fun knownDevices(): List<Device> = devices.values.toList()

    /** Puts a sensor phone in an account (or none), with a name for it and optionally its usual car. */
    fun assign(deviceId: String, account: String?, label: String, car: String?) {
        require(account == null || account in accounts)
        device(deviceId).apply { this.account = account; this.label = label; this.car = if (account == null) null else car }
        save()
    }

    fun devicesOf(account: String) = devices.values.filter { it.account == account }

    /** Chooses the car for one session. */
    fun setSessionCar(deviceId: String, session: String, car: String?) {
        val key = "$deviceId/$session"
        if (car == null) sessions.remove(key) else sessions[key] = "${device(deviceId).account}/$car"
        save()
    }

    /** The car this session is processed with, or null if there is none to use. */
    fun carFor(deviceId: String, session: String): Car? {
        val d = devices[deviceId] ?: return null
        val account = d.account ?: return null
        sessions["$deviceId/$session"]?.substringAfter('/')?.let { id -> car(account, id)?.let { return it } }
        d.car?.let { id -> car(account, id)?.let { return it } }
        return cars(account).singleOrNull()
    }

    fun accountOf(deviceId: String): String? = devices[deviceId]?.account

    companion object {
        val NAME = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
