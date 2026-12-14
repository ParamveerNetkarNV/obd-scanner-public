package com.example.obdalerts

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

data class SensorProgress(val completed: Int, val total: Int)

/** Latest data, shared between the background service, the phone screen and Android Auto. */
object ObdState {
    @Volatile var rows: List<Row> = emptyList()
    @Volatile var rowsVersion: Long = 0
    @Volatile var status: String = "Not connected"
    @Volatile var sensorProgress = SensorProgress(0, 0)
    @Volatile var sensorHistory: Map<Int, List<ObdExchange>> = emptyMap()
    /** True while the module scan has the adapter; the background service steps aside. */
    @Volatile var scanning: Boolean = false
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val historyLock = Any()

    fun update(
        newStatus: String? = null,
        newRows: List<Row>? = null,
        newSensorProgress: SensorProgress? = null,
    ) {
        newStatus?.let { status = it }
        newRows?.let {
            rows = it
            rowsVersion++
            recordSensorExchanges(it)
        }
        newSensorProgress?.let { sensorProgress = it }
        listeners.forEach { it() }
    }

    fun resetSensorSession() {
        synchronized(historyLock) {
            sensorHistory = emptyMap()
        }
        listeners.forEach { it() }
    }

    private fun recordSensorExchanges(newRows: List<Row>) {
        synchronized(historyLock) {
            val updated = sensorHistory.toMutableMap()
            newRows.forEach { row ->
                val exchange = row.exchange ?: return@forEach
                val history = (updated[exchange.pid].orEmpty() + exchange).takeLast(MAX_HISTORY_PER_PID)
                updated[exchange.pid] = history
            }
            sensorHistory = updated
        }
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private const val MAX_HISTORY_PER_PID = 60
}

/** Saved choices: which adapter to use, and whether auto-connect is on. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("obd", Context.MODE_PRIVATE)
    fun adapter(c: Context): String? = sp(c).getString("adapter", null)
    fun auto(c: Context): Boolean = sp(c).getBoolean("auto", false)
    fun save(c: Context, address: String?, auto: Boolean) {
        sp(c).edit().putString("adapter", address).putBoolean("auto", auto).apply()
    }
}
