package com.example.obdalerts

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class CanMonitorUnsupportedException :
    IllegalStateException("Adapter does not support ATMA monitor mode")

/**
 * Read-only ELM327 client over Bluetooth Classic (SPP).
 *
 * Uses only standard OBD-II read modes:
 *   01 = live sensor data, 03 = stored fault codes.
 * Clearing codes (mode 04) and any write commands are deliberately not implemented.
 */
class Elm327(private val device: BluetoothDevice) {

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    @SuppressLint("MissingPermission")
    fun connect(shouldStop: () -> Boolean = { false }) {
        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        s.connect()
        socket = s
        input = s.inputStream
        output = s.outputStream
        // Keep ECU response headers and byte spacing for the sensor diagnostic trace.
        for (command in listOf("ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP0")) {
            if (shouldStop()) break
            send(command)
        }
    }

    fun close() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        input = null
        output = null
    }

    /** Sends one command and returns the reply, without the '>' prompt. */
    @Synchronized
    fun send(cmd: String): String {
        val out = output ?: error("Not connected")
        val inp = input ?: error("Not connected")
        out.write((cmd + "\r").toByteArray())
        out.flush()
        val sb = StringBuilder()
        val deadline = System.nanoTime() + RESPONSE_TIMEOUT_NANOS
        while (true) {
            if (inp.available() == 0) {
                if (System.nanoTime() >= deadline) {
                    error("Timed out waiting for adapter reply to '$cmd'")
                }
                Thread.sleep(MONITOR_POLL_MS)
                continue
            }
            val b = inp.read()
            if (b == -1) error("Connection closed")
            val c = (b and 0xFF).toChar()
            if (c == '>') break
            sb.append(c)
        }
        return sb.toString()
    }

    /**
     * Asks the car which Mode 01 PIDs it supports. Each block of 32 PIDs has a
     * bitmap; the last bit says whether the next block (0x20 further on) exists.
     */
    fun readSupportedPids(shouldStop: () -> Boolean = { false }): List<Int> {
        val found = mutableListOf<Int>()
        var base = 0x00
        while (base <= 0xE0 && !shouldStop()) {
            val data = ObdResponseParser.dataAfter(
                send("01%02X".format(base)),
                "41%02X".format(base),
            ) ?: break
            if (data.size < 4) break
            val bits = (data[0] shl 24) or (data[1] shl 16) or (data[2] shl 8) or data[3]
            for (i in 0 until 32) {
                if (((bits ushr (31 - i)) and 1) == 1) found += base + i + 1
            }
            if ((bits and 1) == 0) break
            base += 0x20
        }
        return found
    }

    /** Captures the raw adapter reply and decoded data bytes for a Mode 01 PID. */
    fun readPidExchange(pid: Int): ObdExchange? {
        val request = "01%02X".format(pid)
        val rawResponse = send(request)
        val data = ObdResponseParser.dataAfter(rawResponse, "41%02X".format(pid)) ?: return null
        return ObdExchange(
            pid = pid,
            request = request,
            rawResponse = rawResponse.trim(),
            dataBytes = data.toList(),
            capturedAtMillis = System.currentTimeMillis(),
        )
    }

    /** Raw data bytes for one Mode 01 PID, or null if the car did not answer. */
    fun readPid(pid: Int): IntArray? = readPidExchange(pid)?.dataBytes?.toIntArray()

    /** Stored engine-ECU fault codes (mode 03), e.g. "P0133". */
    fun readDtcs(): List<String> {
        val codes = mutableListOf<String>()
        for (data in ObdResponseParser.payloadsAfter(send("03"), "43")) {
            data.joinToString("") { "%02X".format(it) }.chunked(4)
                .filter { it.length == 4 && it != "0000" }
                .forEach { codes += decodeDtc(it) }
        }
        return codes.distinct()
    }

    /** Captures raw 29-bit CAN monitor output without sending diagnostic requests. */
    @Synchronized
    fun monitorCan(
        durationMillis: Long,
        onFrame: (String) -> Unit,
        onProgress: (Int) -> Unit,
        shouldStop: () -> Boolean = { false },
    ): Int {
        require(durationMillis in 1L..MAX_MONITOR_DURATION_MS)
        val out = output ?: error("Not connected")
        val inp = input ?: error("Not connected")

        listOf("ATE0", "ATL1", "ATS1", "ATH1", "ATSP7").forEach { send(it) }

        val line = StringBuilder()
        var frames = 0
        var promptReceived = false
        var monitorActive = false

        fun consumeByte(value: Int) {
            when (val character = (value and 0xFF).toChar()) {
                '>' -> promptReceived = true
                '\r', '\n' -> {
                    val frame = line.toString().trim()
                    line.setLength(0)
                    if (frame == "?") throw CanMonitorUnsupportedException()
                    if (frame.isNotEmpty()) {
                        onFrame(frame)
                        frames++
                    }
                }
                else -> {
                    if (line.length >= MAX_MONITOR_LINE_LENGTH) {
                        error("Adapter returned an overlong CAN monitor line")
                    }
                    line.append(character)
                }
            }
        }

        fun flushLine() {
            val frame = line.toString().trim()
            line.setLength(0)
            if (frame == "?") throw CanMonitorUnsupportedException()
            if (frame.isNotEmpty()) {
                onFrame(frame)
                frames++
            }
        }

        try {
            out.write("ATMA\r".toByteArray())
            out.flush()
            monitorActive = true

            val startedAt = System.nanoTime()
            val durationNanos = durationMillis * NANOS_PER_MILLI
            var lastProgress = -1
            while (!promptReceived && !shouldStop()) {
                val elapsedMillis = (System.nanoTime() - startedAt) / NANOS_PER_MILLI
                if (elapsedMillis >= durationNanos) break
                val elapsedSeconds = (elapsedMillis / 1_000_000L).toInt()
                if (elapsedSeconds != lastProgress) {
                    lastProgress = elapsedSeconds
                    onProgress(elapsedSeconds)
                }

                if (inp.available() == 0) {
                    Thread.sleep(MONITOR_POLL_MS)
                } else {
                    val value = inp.read()
                    if (value == -1) error("Connection closed during CAN capture")
                    consumeByte(value)
                }
            }

            flushLine()
            if (promptReceived) {
                error("Adapter exited ATMA monitor mode before the capture completed")
            }

            out.write("\r".toByteArray())
            out.flush()
            monitorActive = false

            val stopDeadline = System.nanoTime() + STOP_TIMEOUT_NANOS
            while (!promptReceived && System.nanoTime() < stopDeadline) {
                if (inp.available() == 0) {
                    Thread.sleep(MONITOR_POLL_MS)
                } else {
                    val value = inp.read()
                    if (value == -1) error("Connection closed while stopping CAN capture")
                    consumeByte(value)
                }
            }
            flushLine()
            if (!promptReceived) error("Adapter did not stop ATMA monitor mode")

            val elapsedSeconds =
                ((System.nanoTime() - startedAt) / NANOS_PER_MILLI / 1_000L).toInt()
            onProgress(elapsedSeconds.coerceAtMost((durationMillis / 1_000L).toInt()))
            return frames
        } finally {
            if (monitorActive) {
                out.write("\r".toByteArray())
                out.flush()
            }
        }
    }

    private fun decodeDtc(hex4: String): String {
        val v = hex4.toInt(16)
        val letter = when (v shr 14) {
            0 -> 'P'
            1 -> 'C'
            2 -> 'B'
            else -> 'U'
        }
        val digit1 = (v shr 12) and 0x3
        val rest = String.format("%03X", v and 0x0FFF)
        return "$letter$digit1$rest"
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val MAX_MONITOR_DURATION_MS = 60_000L
        private const val MAX_MONITOR_LINE_LENGTH = 512
        private const val MONITOR_POLL_MS = 10L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val RESPONSE_TIMEOUT_NANOS = 5_000_000_000L
        private const val STOP_TIMEOUT_NANOS = 2_000_000_000L
    }
}

internal object ObdResponseParser {
    fun dataAfter(reply: String, marker: String): IntArray? =
        payloadsAfter(reply, marker).firstOrNull()

    fun payloadsAfter(reply: String, marker: String): List<IntArray> =
        reply.lineSequence().mapNotNull { raw ->
            val line = cleanLine(raw)
            val markerIndex = line.indexOf(marker)
            if (markerIndex < 0) {
                null
            } else {
                line.substring(markerIndex + marker.length)
                    .chunked(2)
                    .filter { it.length == 2 }
                    .map { it.toInt(16) }
                    .toIntArray()
            }
        }.toList()

    /** Removes multi-frame index prefixes ("0:") and non-hex noise, uppercased. */
    private fun cleanLine(raw: String): String =
        raw.replace(Regex("^\\d+:"), "").filter { it.isLetterOrDigit() }.uppercase()
}
