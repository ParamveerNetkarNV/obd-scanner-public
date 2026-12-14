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
class SensorLogger(context: Context) {

    private val dir = File(context.filesDir, "logs").apply { mkdirs() }
    private var writer: BufferedWriter? = null
    private var currentDay: String? = null
    private var lastWrite = 0L

    private fun day(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /** Writes the rows at most once per [intervalMs]. */
    @Synchronized
    fun maybeLog(rows: List<Row>, intervalMs: Long = 5_000L) {
        val now = System.currentTimeMillis()
        if (rows.isEmpty() || now - lastWrite < intervalMs) return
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
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }

    /** Today's log file (may not exist yet). */
    fun todayFile(): File = File(dir, "obd-${day()}.csv")

    private fun csv(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""
}
