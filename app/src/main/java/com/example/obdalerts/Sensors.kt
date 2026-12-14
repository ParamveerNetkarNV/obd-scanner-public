package com.example.obdalerts

/**
 * A standard OBD-II Mode 01 sensor: how to decode its bytes and when to warn.
 * Thresholds are starting points; adjust them for your car.
 */
class Sensor(
    val name: String,
    val unit: String,
    val decode: (IntArray) -> Double,
    val warn: (Double) -> Boolean = { false },
)

/** One line shown in the app. */
data class Row(val name: String, val value: String, val warning: Boolean)

object SensorCatalog {
    private fun a(d: IntArray): Double = d.getOrElse(0) { 0 }.toDouble()
    private fun ab(d: IntArray): Double =
        (d.getOrElse(0) { 0 } * 256 + d.getOrElse(1) { 0 }).toDouble()
    private fun pct(d: IntArray): Double = a(d) * 100 / 255
    private fun trim(d: IntArray): Double = (a(d) - 128) * 100 / 128

    val byPid: Map<Int, Sensor> = mapOf(
        0x04 to Sensor("Engine load", "%", { pct(it) }),
        0x05 to Sensor("Coolant temperature", "°C", { a(it) - 40 }, { it > 105 }),
        0x06 to Sensor("Short-term fuel trim", "%", { trim(it) }, { Math.abs(it) > 25 }),
        0x07 to Sensor("Long-term fuel trim", "%", { trim(it) }, { Math.abs(it) > 20 }),
        0x08 to Sensor("Short-term fuel trim (bank 2)", "%", { trim(it) }, { Math.abs(it) > 25 }),
        0x09 to Sensor("Long-term fuel trim (bank 2)", "%", { trim(it) }, { Math.abs(it) > 20 }),
        0x0A to Sensor("Fuel pressure", "kPa", { a(it) * 3 }),
        0x0B to Sensor("Intake manifold pressure", "kPa", { a(it) }),
        0x0C to Sensor("Engine RPM", "rpm", { ab(it) / 4 }),
        0x0D to Sensor("Vehicle speed", "km/h", { a(it) }),
        0x0E to Sensor("Timing advance", "°", { a(it) / 2 - 64 }),
        0x0F to Sensor("Intake air temperature", "°C", { a(it) - 40 }, { it > 60 }),
        0x10 to Sensor("Mass air flow", "g/s", { ab(it) / 100 }),
        0x11 to Sensor("Throttle plate position", "%", { pct(it) }),
        0x1F to Sensor("Engine run time", "s", { ab(it) }),
        0x21 to Sensor("Distance with MIL on", "km", { ab(it) }),
        0x22 to Sensor("Fuel rail pressure (relative)", "kPa", { ab(it) * 0.079 }),
        0x23 to Sensor("Fuel rail pressure (diesel)", "kPa", { ab(it) * 10 }),
        0x2C to Sensor("Commanded EGR position", "%", { pct(it) }),
        0x2D to Sensor("EGR error", "%", { trim(it) }),
        0x2E to Sensor("Evaporative purge", "%", { pct(it) }),
        0x2F to Sensor("Fuel level", "%", { pct(it) }, { it < 10 }),
        0x30 to Sensor("Warm-ups since codes cleared", "cycles", { a(it) }),
        0x31 to Sensor("Distance since codes cleared", "km", { ab(it) }),
        0x32 to Sensor("Evaporative system pressure", "Pa", { ab(it) / 4 }),
        0x33 to Sensor("Barometric pressure", "kPa", { a(it) }),
        0x3C to Sensor("Catalyst temperature (bank 1, sensor 1)", "°C", { ab(it) / 10 - 40 }),
        0x3D to Sensor("Catalyst temperature (bank 2, sensor 1)", "°C", { ab(it) / 10 - 40 }),
        0x3E to Sensor("Catalyst temperature (bank 1, sensor 2)", "°C", { ab(it) / 10 - 40 }),
        0x3F to Sensor("Catalyst temperature (bank 2, sensor 2)", "°C", { ab(it) / 10 - 40 }),
        0x42 to Sensor("Control module voltage", "V", { ab(it) / 1000 }, { it < 12.0 }),
        0x43 to Sensor("Absolute load", "%", { ab(it) * 100 / 255 }),
        0x44 to Sensor("Commanded equivalence ratio", "ratio", { ab(it) / 32768 }),
        0x45 to Sensor("Relative throttle position", "%", { pct(it) }),
        0x46 to Sensor("Ambient air temperature", "°C", { a(it) - 40 }),
        0x47 to Sensor("Absolute throttle position B", "%", { pct(it) }),
        0x48 to Sensor("Absolute throttle position C", "%", { pct(it) }),
        0x49 to Sensor("Accelerator pedal position D", "%", { pct(it) }),
        0x4A to Sensor("Accelerator pedal position E", "%", { pct(it) }),
        0x4B to Sensor("Accelerator pedal position F", "%", { pct(it) }),
        0x4C to Sensor("Commanded throttle actuator", "%", { pct(it) }),
        0x4D to Sensor("Time with MIL on", "min", { ab(it) }),
        0x4E to Sensor("Time since codes cleared", "min", { ab(it) }),
        0x50 to Sensor("Maximum airflow", "g/s", { ab(it) * 10 }),
        0x52 to Sensor("Ethanol fuel content", "%", { pct(it) }),
        0x5B to Sensor("Hybrid battery remaining life", "%", { pct(it) }),
        0x5C to Sensor("Oil temperature", "°C", { a(it) - 40 }, { it > 120 }),
        0x5D to Sensor("Fuel injection timing", "°", { ab(it) / 128 - 210 }),
        0x5E to Sensor("Fuel rate", "L/h", { ab(it) / 20 }),
        0x61 to Sensor("Driver-demand engine torque", "%", { a(it) - 125 }),
        0x62 to Sensor("Actual engine torque", "%", { a(it) - 125 }),
        0x63 to Sensor("Engine reference torque", "Nm", { ab(it) }),
    )
}

/** Builds the list of rows for one poll cycle. */
object Monitor {
    enum class Mode { ALL, WARNINGS, OTHERS }

    fun rows(
        supported: List<Int>,
        read: (Int) -> IntArray?,
        dtcs: List<String>,
        progress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Row> {
        val out = mutableListOf<Row>()
        dtcs.forEach { out += Row("Stored fault code", it, true) }
        progress(0, supported.size)
        supported.forEachIndexed { index, pid ->
            val data = read(pid)
            if (data != null) {
                val sensor = SensorCatalog.byPid[pid]
                if (sensor == null) {
                    // Supported by the car but not in our list: show the raw bytes.
                    val hex = data.joinToString(" ") { "%02X".format(it) }
                    out += Row("Unmapped standard PID %02X".format(pid), hex, false)
                } else {
                    val v = sensor.decode(data)
                    out += Row(sensor.name, "%.1f %s".format(v, sensor.unit), sensor.warn(v))
                }
            }
            progress(index + 1, supported.size)
        }
        return out
    }

    fun filter(rows: List<Row>, mode: Mode): List<Row> = when (mode) {
        Mode.ALL -> rows
        Mode.WARNINGS -> rows.filter { it.warning }
        Mode.OTHERS -> rows.filter { !it.warning }
    }
}
