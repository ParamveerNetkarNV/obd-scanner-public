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
data class ObdExchange(
    val pid: Int,
    val request: String,
    val rawResponse: String,
    val dataBytes: List<Int>,
    val capturedAtMillis: Long,
) {
    val responsePayload: List<Int>
        get() = listOf(0x41, pid) + dataBytes
}

data class Row(
    val name: String,
    val value: String,
    val warning: Boolean,
    val pid: Int? = null,
    val exchange: ObdExchange? = null,
)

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
        0x49 to Sensor("Pedal position sensor D", "%", { pct(it) }),
        0x4A to Sensor("Pedal position sensor E", "%", { pct(it) }),
        0x4B to Sensor("Pedal position sensor F", "%", { pct(it) }),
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

    val decodeFormulaByPid: Map<Int, String> = mapOf(
        0x04 to "A * 100 / 255",
        0x05 to "A - 40",
        0x06 to "(A - 128) * 100 / 128",
        0x07 to "(A - 128) * 100 / 128",
        0x08 to "(A - 128) * 100 / 128",
        0x09 to "(A - 128) * 100 / 128",
        0x0A to "A * 3",
        0x0B to "A",
        0x0C to "(256 * A + B) / 4",
        0x0D to "A",
        0x0E to "A / 2 - 64",
        0x0F to "A - 40",
        0x10 to "(256 * A + B) / 100",
        0x11 to "A * 100 / 255",
        0x1F to "256 * A + B",
        0x21 to "256 * A + B",
        0x22 to "(256 * A + B) * 0.079",
        0x23 to "(256 * A + B) * 10",
        0x2C to "A * 100 / 255",
        0x2D to "(A - 128) * 100 / 128",
        0x2E to "A * 100 / 255",
        0x2F to "A * 100 / 255",
        0x30 to "A",
        0x31 to "256 * A + B",
        0x32 to "(256 * A + B) / 4",
        0x33 to "A",
        0x3C to "(256 * A + B) / 10 - 40",
        0x3D to "(256 * A + B) / 10 - 40",
        0x3E to "(256 * A + B) / 10 - 40",
        0x3F to "(256 * A + B) / 10 - 40",
        0x42 to "(256 * A + B) / 1000",
        0x43 to "(256 * A + B) * 100 / 255",
        0x44 to "(256 * A + B) / 32768",
        0x45 to "A * 100 / 255",
        0x46 to "A - 40",
        0x47 to "A * 100 / 255",
        0x48 to "A * 100 / 255",
        0x49 to "A * 100 / 255",
        0x4A to "A * 100 / 255",
        0x4B to "A * 100 / 255",
        0x4C to "A * 100 / 255",
        0x4D to "256 * A + B",
        0x4E to "256 * A + B",
        0x50 to "(256 * A + B) * 10",
        0x52 to "A * 100 / 255",
        0x5B to "A * 100 / 255",
        0x5C to "A - 40",
        0x5D to "(256 * A + B) / 128 - 210",
        0x5E to "(256 * A + B) / 20",
        0x61 to "A - 125",
        0x62 to "A - 125",
        0x63 to "256 * A + B",
    )

    fun decodeFormula(pid: Int): String =
        decodeFormulaByPid[pid] ?: "Not decoded by this app; raw response bytes are shown."

    fun pidForName(name: String): Int? =
        byPid.entries.firstOrNull { it.value.name == name }?.key
}

/** Builds the list of rows for one poll cycle. */
object Monitor {
    enum class Mode { ALL, WARNINGS, OTHERS }

    private val priorityPids = listOf(0x05, 0x0C, 0x49, 0x4A, 0x4B)

    /** Poll key live gauges even when an ECU's supported-PID bitmap is incomplete. */
    fun pidsToRead(supported: List<Int>): List<Int> =
        (supported + priorityPids).distinct().sorted()

    fun priorityPidsFor(supported: List<Int>): List<Int> =
        priorityPids.filter { it in supported }

    fun rows(
        supported: List<Int>,
        read: (Int) -> ObdExchange?,
        dtcs: List<String>,
        progress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Row> {
        val out = mutableListOf<Row>()
        dtcs.forEach { out += Row("Stored fault code", it, true) }
        progress(0, supported.size)
        supported.forEachIndexed { index, pid ->
            val exchange = read(pid)
            if (exchange != null) {
                val data = exchange.dataBytes.toIntArray()
                val sensor = SensorCatalog.byPid[pid]
                if (sensor == null) {
                    // Supported by the car but not in our list: show the raw bytes.
                    val hex = data.joinToString(" ") { "%02X".format(it) }
                    out += Row("Unmapped standard PID %02X".format(pid), hex, false, pid, exchange)
                } else {
                    val v = sensor.decode(data)
                    out += Row(
                        sensor.name,
                        "%.1f %s".format(v, sensor.unit),
                        sensor.warn(v),
                        pid,
                        exchange,
                    )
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
