package com.example.obdalerts

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

data class SensorProgress(val completed: Int, val total: Int)

/** Latest data, shared between the background service, the phone screen and Android Auto. */
object ObdState {
    @Volatile var rows: List<Row> = emptyList()
    @Volatile var status: String = "Not connected"
    @Volatile var sensorProgress = SensorProgress(0, 0)
    /** True while the module scan has the adapter; the background service steps aside. */
    @Volatile var scanning: Boolean = false
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun update(
        newStatus: String? = null,
        newRows: List<Row>? = null,
        newSensorProgress: SensorProgress? = null,
    ) {
        newStatus?.let { status = it }
        newRows?.let { rows = it }
        newSensorProgress?.let { sensorProgress = it }
        listeners.forEach { it() }
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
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
