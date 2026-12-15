package com.example.obdalerts

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CanSignalPhase(
    val state: String,
    val frames: List<String>,
    val standardPids: Map<Int, List<Int>> = emptyMap(),
    val canMonitoringAvailable: Boolean = true,
)

data class CanSignalCandidate(
    val source: String,
    val identifier: String,
    val payloadByte: Int,
    val changedBits: Int,
    val valuesByState: Map<String, Int>,
    val phaseCount: Int,
    val minimumSamplesPerPhase: Int,
) {
    fun summary(): String = buildString {
        append(if (source == "CAN") "CAN ID $identifier" else "$source PID $identifier")
        append(" · payload byte[$payloadByte] · bits ")
        append((0..7).filter { changedBits and (1 shl it) != 0 }.joinToString(","))
        append(" (bit 0 = LSB) · ")
        append(valuesByState.entries.joinToString(", ") { (state, value) ->
            "$state=0x%02X".format(Locale.US, value)
        })
    }
}

object CanSignalDiscovery {
    private data class FrameKey(val identifier: String, val length: Int)

    fun analyze(phases: List<CanSignalPhase>): List<CanSignalCandidate> {
        if (phases.size < 2) return emptyList()

        val parsedPhases = phases.map { phase ->
            phase.state to phase.frames.mapNotNull(::parseFrame)
                .groupBy { FrameKey(it.identifier, it.bytes.size) }
        }
        val keys = parsedPhases.flatMap { it.second.keys }.toSet()
        val candidates = mutableListOf<CanSignalCandidate>()

        keys.forEach { key ->
            for (byteIndex in 0 until key.length) {
                val stableBitByPhase = parsedPhases.map { (_, framesByKey) ->
                    val samples = framesByKey[key].orEmpty()
                    if (samples.size < MIN_SAMPLES_PER_PHASE) {
                        null
                    } else {
                        IntArray(8) { bit ->
                            val ones = samples.count { it.bytes[byteIndex] and (1 shl bit) != 0 }
                            val zeros = samples.size - ones
                            when {
                                ones.toDouble() / samples.size >= MIN_STABLE_SHARE -> 1
                                zeros.toDouble() / samples.size >= MIN_STABLE_SHARE -> 0
                                else -> -1
                            }
                        }
                    }
                }

                val changedBits = (0..7).fold(0) { mask, bit ->
                    val valuesByState = stableValuesByState(phases, stableBitByPhase, bit)
                    if (valuesByState != null && valuesByState.values.toSet().size > 1) {
                        mask or (1 shl bit)
                    } else {
                        mask
                    }
                }
                if (changedBits == 0) continue

                val valuesByState = linkedMapOf<String, Int>()
                phases.map { it.state }.distinct().forEach { state ->
                    val bitsForState = IntArray(8) { bit ->
                        stableValuesByState(phases, stableBitByPhase, bit)?.get(state) ?: 0
                    }
                    val encoded = (0..7).fold(0) { value, bit ->
                        if (changedBits and (1 shl bit) != 0 && bitsForState[bit] == 1) {
                            value or (1 shl bit)
                        } else {
                            value
                        }
                    }
                    valuesByState[state] = encoded
                }

                val sampleCounts = parsedPhases.mapNotNull { (_, framesByKey) ->
                    framesByKey[key]?.size
                }
                candidates += CanSignalCandidate(
                    source = "CAN",
                    identifier = key.identifier,
                    payloadByte = byteIndex,
                    changedBits = changedBits,
                    valuesByState = valuesByState,
                    phaseCount = phases.size,
                    minimumSamplesPerPhase = sampleCounts.minOrNull() ?: 0,
                )
            }
        }

        return candidates.sortedWith(
            compareByDescending<CanSignalCandidate> { it.phaseCount }
                .thenByDescending { it.minimumSamplesPerPhase }
                .thenBy { it.identifier }
                .thenBy { it.payloadByte },
        )
    }

    fun analyzeStandardPids(phases: List<CanSignalPhase>): List<CanSignalCandidate> {
        if (phases.size < 2) return emptyList()

        val pids = phases.flatMap { it.standardPids.keys }.toSet()
        val candidates = mutableListOf<CanSignalCandidate>()
        pids.forEach { pid ->
            val payloadLengths = phases.mapNotNull { it.standardPids[pid]?.size }.distinct()
            payloadLengths.forEach { length ->
                for (byteIndex in 0 until length) {
                    val stableBitByPhase = phases.map { phase ->
                        val payload = phase.standardPids[pid]
                        if (payload == null || payload.size != length) {
                            null
                        } else {
                            IntArray(8) { bit -> (payload[byteIndex] shr bit) and 1 }
                        }
                    }
                    val changedBits = (0..7).fold(0) { mask, bit ->
                        val valuesByState = stableValuesByState(phases, stableBitByPhase, bit)
                        if (valuesByState != null && valuesByState.values.toSet().size > 1) {
                            mask or (1 shl bit)
                        } else {
                            mask
                        }
                    }
                    if (changedBits == 0) continue

                    val valuesByState = linkedMapOf<String, Int>()
                    phases.map { it.state }.distinct().forEach { state ->
                        val encoded = (0..7).fold(0) { value, bit ->
                            val bitValue = stableValuesByState(
                                phases,
                                stableBitByPhase,
                                bit,
                            )?.get(state) ?: 0
                            if (changedBits and (1 shl bit) != 0 && bitValue == 1) {
                                value or (1 shl bit)
                            } else {
                                value
                            }
                        }
                        valuesByState[state] = encoded
                    }

                    candidates += CanSignalCandidate(
                        source = "Mode 01",
                        identifier = "%02X".format(Locale.US, pid),
                        payloadByte = byteIndex,
                        changedBits = changedBits,
                        valuesByState = valuesByState,
                        phaseCount = phases.size,
                        minimumSamplesPerPhase = 1,
                    )
                }
            }
        }

        return candidates.sortedWith(
            compareBy<CanSignalCandidate> { it.identifier }
                .thenBy { it.payloadByte },
        )
    }

    fun formatReport(
        component: String,
        phases: List<CanSignalPhase>,
        candidates: List<CanSignalCandidate>,
        capturedAt: Long = System.currentTimeMillis(),
    ): String = buildString {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            .format(Date(capturedAt))
        appendLine("OBD Alerts - guided vehicle signal discovery")
        appendLine("Component: $component")
        appendLine("Completed: $stamp")
        appendLine("Mode: read-only standard Mode 01 PID requests and passive ELM327 ATMA CAN monitoring")
        appendLine("No vehicle-control or write commands are sent.")
        appendLine("Analysis: repeated standard PID and CAN payload bit changes across the prompted states")
        appendLine("Standard PID samples are read-only Mode 01 responses; CAN frames are passively monitored.")
        appendLine("A candidate is a correlation, not a verified Honda signal definition.")
        appendLine("Raw frames may contain vehicle-identifying information.")
        appendLine()

        phases.forEachIndexed { index, phase ->
            val monitorStatus = if (phase.canMonitoringAvailable) "available" else "unavailable"
            appendLine(
                "=== Phase ${index + 1}: ${phase.state} " +
                    "(${phase.frames.size} CAN frames; monitor $monitorStatus) ===",
            )
            phase.standardPids.forEach { (pid, bytes) ->
                appendLine(
                    "Mode 01 PID %02X: %s".format(
                        Locale.US,
                        pid,
                        bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
                    ),
                )
            }
            phase.frames.forEach { appendLine(it) }
            appendLine()
        }

        appendLine("=== Stable changed-byte candidates ===")
        if (candidates.isEmpty()) {
            appendLine("No repeatable candidate signal was found.")
        } else {
            candidates.forEachIndexed { index, candidate ->
                appendLine("${index + 1}. ${candidate.summary()}")
                appendLine(
                    "   ${candidate.phaseCount} phases; at least " +
                        "${candidate.minimumSamplesPerPhase} samples per phase",
                )
            }
        }
    }

    fun appendMapping(file: File, component: String, candidate: CanSignalCandidate) {
        appendMappings(file, component, listOf(candidate))
    }

    fun appendMappings(file: File, component: String, candidates: List<CanSignalCandidate>) {
        if (candidates.isEmpty()) return
        file.parentFile?.mkdirs()
        val includeHeader = !file.exists() || file.length() == 0L
        file.appendText(buildString {
            if (includeHeader) {
                appendLine(
                    "component,source,identifier,payload_byte,changed_bits,state_values,confirmed_at",
                )
            }
            val confirmedAt =
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            candidates.forEach { candidate ->
                val stateValues = candidate.valuesByState.entries.joinToString(";") { (state, value) ->
                    "$state=0x%02X".format(Locale.US, value)
                }
                appendLine(
                    listOf(
                        component,
                        candidate.source,
                        candidate.identifier,
                        candidate.payloadByte.toString(),
                        (0..7).filter { candidate.changedBits and (1 shl it) != 0 }
                            .joinToString("|"),
                        stateValues,
                        confirmedAt,
                    ).joinToString(",") { csv(it) },
                )
            }
        })
    }

    private fun stableValuesByState(
        phases: List<CanSignalPhase>,
        stableBitByPhase: List<IntArray?>,
        bit: Int,
    ): Map<String, Int>? {
        val byState = linkedMapOf<String, MutableList<Int>>()
        phases.forEachIndexed { index, phase ->
            val value = stableBitByPhase[index]?.get(bit) ?: return null
            if (value < 0) return null
            byState.getOrPut(phase.state) { mutableListOf() } += value
        }
        if (byState.values.any { values -> values.distinct().size != 1 }) return null
        return byState.mapValues { (_, values) -> values.first() }
    }

    private fun parseFrame(line: String): ParsedCanFrame? {
        val content = line.substringAfterLast('|', line).trim()
            .replace(Regex("^\\d+\\s*:\\s*"), "")
        val tokens = content.split(Regex("\\s+")).filter { it.isNotBlank() }
        val identifier = tokens.firstOrNull()?.uppercase(Locale.US) ?: return null
        if (!CAN_ID.matches(identifier)) return null

        var dataTokens = tokens.drop(1)
        val lengthToken = dataTokens.firstOrNull()
        val declaredLength = lengthToken?.toIntOrNull()
        if (declaredLength != null &&
            declaredLength in 1..8 &&
            dataTokens.size == declaredLength + 1
        ) {
            dataTokens = dataTokens.drop(1)
        }
        if (dataTokens.isEmpty() || dataTokens.size > 8) return null
        if (dataTokens.any { !CAN_BYTE.matches(it) }) return null

        return ParsedCanFrame(
            identifier = identifier,
            bytes = dataTokens.map { it.toInt(16) }.toIntArray(),
        )
    }

    private data class ParsedCanFrame(val identifier: String, val bytes: IntArray)

    private fun csv(value: String): String =
        "\"" + value.replace("\"", "\"\"") + "\""

    private val CAN_ID = Regex("^[0-9A-F]{3,8}$")
    private val CAN_BYTE = Regex("^[0-9A-Fa-f]{2}$")
    private const val MIN_SAMPLES_PER_PHASE = 2
    private const val MIN_STABLE_SHARE = 0.9
}
