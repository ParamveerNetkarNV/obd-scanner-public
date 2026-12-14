package com.example.obdalerts

/** Result of a module scan: the text report and how many addresses answered. */
class ScanReport(val text: String, val hits: Int)

/** Completed diagnostic addresses, reported modules and the current bus scan. */
data class ScanProgress(
    val completed: Int,
    val total: Int,
    val modulesFound: Int,
    val phase: String,
)

/**
 * Read-only probe of the car's diagnostic network.
 *
 * For each possible module address it sends a "tester present" request (service 0x3E),
 * which changes nothing in the car. Modules that answer are then asked for their
 * identification and stored fault codes (services 0x22 and 0x19, both read-only).
 * No session control, security access, write, clear or reset requests are sent.
 */
object ModuleScan {

    private val NO_ANSWER = listOf("NO DATA", "UNABLE", "CAN ERROR", "BUS", "?", "ERROR", "STOPPED")
    const val TOTAL_ADDRESSES = 512

    fun run(elm: Elm327, progress: (ScanProgress) -> Unit): ScanReport {
        val sb = StringBuilder("OBD Alerts module scan (read-only)\n")
        var hits = 0
        var completed = 0

        fun report(phase: String, force: Boolean = false) {
            if (force || completed % 4 == 0 || completed == TOTAL_ADDRESSES) {
                progress(ScanProgress(completed, TOTAL_ADDRESSES, hits, phase))
            }
        }

        // Pass 1: 11-bit CAN, 500 kbit/s, addresses 0x700-0x7FF.
        setup(elm, "6", "ATSH7E0", mask = "000")
        sb.append("\n== 11-bit CAN, 500 kbit/s ==\n")
        report("11-bit CAN", force = true)
        for (id in 0x700..0x7FF) {
            hits += probe(elm, "%03X".format(id), sb)
            completed++
            report("11-bit CAN")
        }

        // Pass 2: 29-bit CAN (ISO 15765-4 physical addressing 18DAxxF1).
        setup(elm, "7", "ATSH18DA10F1", mask = "00000000")
        sb.append("\n== 29-bit CAN, 500 kbit/s ==\n")
        report("29-bit CAN", force = true)
        for (t in 0x00..0xFF) {
            hits += probe(elm, "18DA%02XF1".format(t), sb)
            completed++
            report("29-bit CAN")
        }

        sb.append("\nModules that answered: $hits\n")
        return ScanReport(sb.toString(), hits)
    }

    private fun setup(elm: Elm327, protocol: String, header: String, mask: String) {
        listOf(
            "ATE0", "ATL0", "ATS0", "ATH1", "ATCAF1", "ATST20",
            "ATSP$protocol", header, "ATCF$mask", "ATCM$mask",
        ).forEach { try { elm.send(it) } catch (_: Exception) { } }
    }

    private fun answered(r: String): Boolean {
        val t = r.trim().uppercase()
        return t.isNotEmpty() && NO_ANSWER.none { t.contains(it) }
    }

    /** Probes one address. Returns 1 if something answered. */
    private fun probe(elm: Elm327, id: String, sb: StringBuilder): Int {
        val reply = try {
            elm.send("ATSH$id")
            elm.send("3E00")
        } catch (e: Exception) {
            return 0
        }
        if (!answered(reply)) return 0
        sb.append("\nAddress $id answered: ${clean(reply)}\n")
        for ((label, cmd) in listOf(
            "Part number (F187)" to "22F187",
            "VIN (F190)" to "22F190",
            "Stored faults" to "1902FF",
        )) {
            val r = try { elm.send(cmd) } catch (e: Exception) { "error" }
            sb.append("  $label: ${if (answered(r)) clean(r) else "no answer"}\n")
        }
        return 1
    }

    private fun clean(s: String) = s.trim().replace("\r", " | ").replace("\n", " | ")
}
