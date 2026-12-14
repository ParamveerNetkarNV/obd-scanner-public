package com.example.obdalerts

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Result of a module scan: the text report and how many addresses answered. */
class ScanReport(val text: String, val respondingAddresses: Int)

/** Completed diagnostic addresses, reported modules and the current bus scan. */
data class ScanProgress(
    val completed: Int,
    val total: Int,
    val respondingAddresses: Int,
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

    const val TOTAL_ADDRESSES = 512

    fun run(elm: Elm327, progress: (ScanProgress) -> Unit): ScanReport {
        val sb = StringBuilder()
        sb.appendLine("OBD Alerts - Vehicle module scan")
        sb.appendLine("Scan started: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())}")
        sb.appendLine("Scan type: Read-only module discovery")
        sb.appendLine("Address is a network identifier; the ECU may not provide a human-readable module name.")
        sb.appendLine("No vehicle settings were changed and no fault codes were cleared.")
        sb.appendLine()
        var respondingAddresses = 0
        var completed = 0

        fun report(phase: String, force: Boolean = false) {
            if (force || completed % 4 == 0 || completed == TOTAL_ADDRESSES) {
                progress(ScanProgress(completed, TOTAL_ADDRESSES, respondingAddresses, phase))
            }
        }

        // Pass 1: 11-bit CAN, 500 kbit/s, addresses 0x700-0x7FF.
        setup(elm, "6", "ATSH7E0", mask = "000")
        sb.appendLine("11-bit CAN network (500 kbit/s)")
        report("11-bit CAN", force = true)
        for (id in 0x700..0x7FF) {
            respondingAddresses += probe(elm, "%03X".format(id), sb, "11-bit CAN")
            completed++
            report("11-bit CAN")
        }

        // Pass 2: 29-bit CAN (ISO 15765-4 physical addressing 18DAxxF1).
        setup(elm, "7", "ATSH18DA10F1", mask = "00000000")
        sb.appendLine()
        sb.appendLine("29-bit CAN network (500 kbit/s)")
        report("29-bit CAN", force = true)
        for (t in 0x00..0xFF) {
            respondingAddresses += probe(elm, "18DA%02XF1".format(t), sb, "29-bit CAN")
            completed++
            report("29-bit CAN")
        }

        sb.appendLine()
        sb.appendLine("Responding diagnostic addresses: $respondingAddresses")
        sb.appendLine(
            "An ECU may answer at more than one address; the count is responding addresses, " +
                "not a guaranteed count of unique physical modules."
        )
        if (respondingAddresses == 0) {
            sb.appendLine("No vehicle modules replied to the scan.")
        }
        return ScanReport(sb.toString(), respondingAddresses)
    }

    private fun setup(elm: Elm327, protocol: String, header: String, mask: String) {
        listOf(
            "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATST20",
            "ATSP$protocol", header, "ATCF$mask", "ATCM$mask",
        ).forEach { try { elm.send(it) } catch (_: Exception) { } }
    }

    /** Probes one address. Returns 1 if something answered. */
    private fun probe(elm: Elm327, id: String, sb: StringBuilder, network: String): Int {
        val reply = try {
            elm.send("ATSH$id")
            elm.send("3E00")
        } catch (e: Exception) {
            return 0
        }
        if (!ModuleScanDecoder.hasResponse(reply)) return 0

        sb.appendLine()
        sb.appendLine("Responding ECU at $id")
        sb.appendLine("Network: $network")
        sb.appendLine(ModuleScanDecoder.formatRead("Presence check", "3E00", reply))
        for ((label, command) in listOf(
            "Module part number" to "22F187",
            "Vehicle identification number" to "22F190",
            "Stored diagnostic faults" to "1902FF",
        )) {
            val response = try {
                elm.send(command)
            } catch (e: Exception) {
                "REQUEST ERROR: ${e.message ?: e.javaClass.simpleName}"
            }
            sb.appendLine(ModuleScanDecoder.formatRead(label, command, response))
        }
        return 1
    }
}

/** Turns ECU replies into readable scan notes while retaining every raw reply. */
internal object ModuleScanDecoder {
    private val noResponseMarkers = listOf(
        "NO DATA",
        "UNABLE",
        "CAN ERROR",
        "BUS",
        "ERROR",
        "STOPPED",
        "REQUEST FAILED",
    )

    private val statusDescriptions = listOf(
        "test was failing when queried",
        "failed during this driving cycle",
        "fault is pending confirmation",
        "fault is confirmed/stored",
        "test has not completed since fault codes were cleared",
        "fault has occurred since fault codes were cleared",
        "test has not completed during this driving cycle",
        "vehicle warning indicator was requested",
    )

    fun hasResponse(reply: String): Boolean {
        val normalized = reply.trim().uppercase(Locale.US)
        return normalized.isNotEmpty() && noResponseMarkers.none { normalized.contains(it) } &&
            !normalized.contains("?")
    }

    fun formatRead(label: String, request: String, reply: String): String = buildString {
        appendLine("  $label")
        appendLine("    Request sent: $request")
        val negativeReply = negativeResponse(reply, request)
        val interpretation = when {
            !hasResponse(reply) -> noResponseExplanation(reply)
            negativeReply != null -> negativeReply
            label == "Presence check" ->
                "The ECU replied to a read-only communication check."
            label == "Module part number" -> explainPartNumber(reply)
            label == "Vehicle identification number" -> explainVin(reply)
            label == "Stored diagnostic faults" -> explainFaults(reply)
            else -> "The ECU replied, but this response type is not decoded by the app."
        }
        appendLine("    Result: ${interpretation.replace("\n", "\n    ")}")
        append("    Raw ECU reply: ${clean(reply).ifBlank { "(empty response)" }}")
    }

    private fun noResponseExplanation(reply: String): String {
        val cleanReply = clean(reply)
        return if (cleanReply.isBlank()) {
            "The ECU did not return this information."
        } else {
            "The ECU did not provide this information (${cleanReply})."
        }
    }

    private fun negativeResponse(reply: String, request: String): String? {
        val service = request.take(2).toIntOrNull(16) ?: return null
        val data = bytesAfter(reply, "7F%02X".format(Locale.US, service)) ?: return null
        if (data.isEmpty()) return null
        val code = data[0]
        val reason = when (code) {
            0x11 -> "this diagnostic service is not supported"
            0x12 -> "this request option is not supported"
            0x13 -> "the request format was not accepted"
            0x22 -> "the vehicle conditions for this request were not met"
            0x31 -> "this data item is not available at this address"
            0x33 -> "the module denied access to this information"
            0x78 -> "the module is still processing the request"
            0x7E -> "this request option is not supported in the current diagnostic session"
            0x7F -> "this service is not supported in the current diagnostic session"
            else -> "the module returned reason code 0x%02X".format(Locale.US, code)
        }
        return "The module declined service 0x%02X because $reason.".format(Locale.US, service)
    }

    private fun explainPartNumber(reply: String): String {
        val partNumber = asciiAfter(reply, "62F187", MAX_ID_TEXT_BYTES)
        return if (partNumber == null) {
            "A reply was received, but its part number could not be read as text."
        } else {
            "ECU part number: $partNumber. This is the module's manufacturer identifier."
        }
    }

    private fun explainVin(reply: String): String {
        val value = asciiAfter(reply, "62F190", VIN_LENGTH)
        return when {
            value == null ->
                "A reply was received, but a readable vehicle identification number was not found."
            value.matches(VIN_PATTERN) ->
                "Vehicle identification number (VIN): $value."
            else ->
                "Identification text returned by the module: $value. " +
                    "It is not a validated 17-character VIN."
        }
    }

    private fun explainFaults(reply: String): String {
        val data = bytesAfter(reply, "5902")
            ?: return "A reply was received, but the stored-fault information could not be decoded."
        if (data.isEmpty()) {
            return "The ECU reply did not include fault-status information."
        }

        val supportedStatusMask = data.first()
        val records = data.drop(1).chunked(DTC_RECORD_SIZE)
        val completeRecords = records.filter { it.size == DTC_RECORD_SIZE }
        val faults = completeRecords.filter { record ->
            record.take(3).any { it != 0 } || record[3] != 0
        }
        val result = StringBuilder()
        if (faults.isEmpty()) {
            result.append("No stored faults were reported by this ECU.")
        } else {
            result.append("This ECU reported ${faults.size} stored fault(s):")
            faults.forEachIndexed { index, record ->
                val code = record.take(3).joinToString("") {
                    "%02X".format(Locale.US, it)
                }
                val status = describeStatus(record[3], supportedStatusMask)
                result.append("\nFault code 0x$code (entry ${index + 1}). ")
                result.append(status)
                result.append(
                    " The code's exact component meaning requires a matching " +
                        "Honda/module-specific code reference."
                )
            }
        }
        if (records.any { it.size != DTC_RECORD_SIZE }) {
            result.append("\nSome fault bytes did not form a complete record; see the raw ECU reply.")
        }
        return result.toString()
    }

    private fun describeStatus(status: Int, supportedMask: Int): String {
        val active = statusDescriptions.mapIndexedNotNull { bit, text ->
            if ((status and supportedMask and (1 shl bit)) != 0) text else null
        }
        return if (active.isEmpty()) {
            "The ECU did not report an active fault status."
        } else {
            "Status: ${active.joinToString("; ")}."
        }
    }

    private fun asciiAfter(reply: String, marker: String, maxBytes: Int): String? {
        val bytes = bytesAfter(reply, marker) ?: return null
        val content = bytes.take(maxBytes).takeWhile { it != 0 }
        if (content.isEmpty() || content.any { it !in MIN_PRINTABLE_ASCII..MAX_PRINTABLE_ASCII }) {
            return null
        }
        return content.map { it.toChar() }.joinToString("").trim().takeIf { it.isNotEmpty() }
    }

    private fun bytesAfter(reply: String, marker: String): List<Int>? {
        val lines = reply.split(Regex("[\\r\\n]+"))
        val firstLineIndex = lines.indexOfFirst { compactHex(it).contains(marker) }
        if (firstLineIndex < 0) return null

        val firstLine = compactHex(lines[firstLineIndex])
        val markerIndex = firstLine.indexOf(marker)
        val payload = StringBuilder(firstLine.substring(markerIndex + marker.length))
        lines.drop(firstLineIndex + 1).forEach { line ->
            val tokens = line.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            var firstDataToken = 0
            val header = tokens.firstOrNull().orEmpty()
            if (header.length == 3 || (header.length == 8 && header.startsWith("18DA"))) {
                firstDataToken++
            }
            val frameType = tokens.getOrNull(firstDataToken)?.toIntOrNull(16)
            if (frameType != null && (frameType and 0xF0) == 0x20) {
                firstDataToken++
            }
            payload.append(tokens.drop(firstDataToken).joinToString("") { compactHex(it) })
        }

        return payload.toString()
            .chunked(2)
            .filter { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16) }
    }

    private fun compactHex(value: String): String =
        value.uppercase(Locale.US).filter { it in HEX_DIGITS }

    private fun clean(reply: String): String =
        reply.replace("\r", " ").replace("\n", " ").replace(Regex("\\s+"), " ").trim()

    private const val DTC_RECORD_SIZE = 4
    private const val VIN_LENGTH = 17
    private const val MAX_ID_TEXT_BYTES = 64
    private const val MIN_PRINTABLE_ASCII = 0x20
    private const val MAX_PRINTABLE_ASCII = 0x7E
    private const val HEX_DIGITS = "0123456789ABCDEF"
    private val VIN_PATTERN = Regex("[A-HJ-NPR-Z0-9]{17}")
}
