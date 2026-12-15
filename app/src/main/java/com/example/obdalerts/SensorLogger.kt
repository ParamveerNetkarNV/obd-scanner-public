package com.example.obdalerts

import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Appends sensor readings to one CSV file per day in the app's private storage.
 * Writes are throttled (every few seconds, not every poll) and buffered,
 * so logging adds very little load to the phone.
 */
class SensorLogger(private val dir: File) {

    constructor(context: Context) : this(File(context.filesDir, "logs"))

    init {
        dir.mkdirs()
    }

    private var writer: BufferedWriter? = null
    private var currentDay: String? = null
    private var lastWrite = 0L
    private var alertDay: String? = null
    private val activeWarnings = mutableMapOf<String, String>()

    private fun day(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /** Writes the rows at most once per [intervalMs]. */
    @Synchronized
    fun maybeLog(rows: List<Row>, intervalMs: Long = 5_000L) {
        if (rows.isEmpty()) return
        logNewWarnings(rows)

        val now = System.currentTimeMillis()
        if (now - lastWrite < intervalMs) return
        lastWrite = now

        val today = day()
        if (today != currentDay) {
            writer?.close()
            val file = File(dir, "obd-$today.csv")
            val isNew = !file.exists() || file.length() == 0L
            val w = BufferedWriter(FileWriter(file, true))
            if (isNew) w.write("time,sensor,value,warning\n")
            writer = w
            currentDay = today
        }

        val w = writer ?: return
        val ts = stamp()
        for (r in rows) {
            w.write("$ts,${csv(r.name)},${csv(r.value)},${if (r.warning) "yes" else "no"}\n")
        }
        w.flush()
    }

    /** Returns recent warning events, newest first. */
    @Synchronized
    fun recentWarnings(days: Int = 30): List<String> =
        dir.listFiles()
            ?.filter { it.name.startsWith("alerts-") && it.extension == "log" }
            ?.sortedByDescending { it.name }
            ?.take(days)
            ?.flatMap { it.readLines().asReversed() }
            .orEmpty()

    /** Today's warning event log, if it has been created. */
    fun todayWarningsFile(): File = File(dir, "alerts-${day()}.log")

    private fun logNewWarnings(rows: List<Row>) {
        val today = day()
        if (today != alertDay) {
            activeWarnings.clear()
            alertDay = today
        }

        val warnings = rows.filter { it.warning }.associateBy { warningKey(it) }
        val newlyActive = warnings.filterKeys { it !in activeWarnings }
        if (newlyActive.isNotEmpty()) {
            FileWriter(todayWarningsFile(), true).use { out ->
                newlyActive.values.forEach { row ->
                    out.write("${stamp()} | WARNING | ${row.name} | ${row.value}\n")
                }
            }
        }
        activeWarnings.keys.retainAll(warnings.keys)
        warnings.forEach { (key, row) -> activeWarnings[key] = row.value }
    }

    private fun warningKey(row: Row): String =
        if (row.name == "Stored fault code") "${row.name}:${row.value}" else row.name

    /** Closes the open file. Call when disconnecting. */
    @Synchronized
    fun close() {
        writer?.close()
        writer = null
        currentDay = null
    }

    /** Deletes daily log files older than [days]. */
    fun pruneOlderThan(days: Int = 30) {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
        dir.listFiles()?.forEach {
            if (it.name != CAN_SIGNAL_MAPPINGS_FILE && it.lastModified() < cutoff) it.delete()
        }
    }

    /** Today's log file (may not exist yet). */
    fun todayFile(): File = File(dir, "obd-${day()}.csv")

    /** Existing sensor, warning, scan, capture, discovery, and mapping files. */
    fun todayFiles(): List<File> {
        val files = mutableListOf<File>()
        listOf(todayFile(), todayWarningsFile())
            .filterTo(files) { it.isFile }

        val todayCompact = day().replace("-", "")
        listOf("scan-$todayCompact-", "can-$todayCompact-", "discovery-$todayCompact-")
            .forEach { prefix ->
                dir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith(prefix) && it.extension == "txt" }
                    ?.sortedByDescending { it.name }
                    ?.let(files::addAll)
            }
        File(dir, CAN_SIGNAL_MAPPINGS_FILE).takeIf { it.isFile }?.let(files::add)

        return files
    }

    private fun csv(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

    companion object {
        const val CAN_SIGNAL_MAPPINGS_FILE = "can-signal-mappings.csv"
    }
}
