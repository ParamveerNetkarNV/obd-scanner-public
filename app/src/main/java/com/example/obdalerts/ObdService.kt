package com.example.obdalerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/**
 * Background service: waits for the saved adapter, connects when the car is on,
 * reads sensors, logs them, and keeps trying again after the car is switched off.
 * Read-only, same as before.
 */
class ObdService : Service() {

    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.save(this, Prefs.adapter(this), false)
            stopWorker()
            ObdState.update(
                newStatus = "Stopped",
                newRows = emptyList(),
                newSensorProgress = SensorProgress(0, 0),
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (worker?.isAlive != true) {
            running = true
            worker = Thread { loop() }.also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopWorker()
        super.onDestroy()
    }

    private fun stopWorker() {
        running = false
        worker?.interrupt()
        worker = null
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("obd", "OBD connection", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = android.app.PendingIntent.getService(
            this, 0,
            Intent(this, ObdService::class.java).setAction(ACTION_STOP),
            android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = Notification.Builder(this, "obd")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("OBD Alerts")
            .setContentText("Waiting for the car / reading sensors")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(1, n)
        }
    }

    private fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun loop() {
        val logger = SensorLogger(this)
        serviceLoop@ while (running) {
            if (ObdState.scanning) {
                sleep(250)
                continue
            }
            val address = Prefs.adapter(this)
            if (address == null || !hasBluetoothPermission()) {
                ObdState.update(
                    newStatus = "Choose an adapter in the app first",
                    newRows = emptyList(),
                    newSensorProgress = SensorProgress(0, 0),
                )
                sleep(10_000)
                continue
            }
            val adapter = getSystemService(BluetoothManager::class.java).adapter
            if (adapter == null || !adapter.isEnabled) {
                ObdState.update(
                    newStatus = "Bluetooth is off",
                    newSensorProgress = SensorProgress(0, 0),
                )
                sleep(15_000)
                continue
            }
            var elm: Elm327? = null
            var adapterLockHeld = false
            var resumeAfterScan = false
            try {
                ObdState.adapterLock.lockInterruptibly()
                adapterLockHeld = true
                if (ObdState.scanning) {
                    resumeAfterScan = true
                    continue@serviceLoop
                }
                ObdState.update(
                    newStatus = "Waiting for car...",
                    newSensorProgress = SensorProgress(0, 0),
                )
                val e = Elm327(adapter.getRemoteDevice(address))
                e.connect { ObdState.scanning }
                elm = e
                if (ObdState.scanning) {
                    resumeAfterScan = true
                    continue@serviceLoop
                }
                ObdState.resetSensorSession()
                val advertisedPids = e.readSupportedPids { ObdState.scanning }
                if (ObdState.scanning) {
                    resumeAfterScan = true
                    continue@serviceLoop
                }
                val supported = Monitor.pidsToRead(advertisedPids)
                val priority = Monitor.priorityPidsFor(supported)
                val background = supported.filterNot { it in priority }
                ObdState.update(
                    newStatus = "Connected. ${advertisedPids.size} supported PIDs; " +
                        "polling key live sensors first, then ${supported.size} total readings."
                )

                val latestRows = linkedMapOf<Int, Row>().apply {
                    ObdState.rows.filter { it.pid != null }.forEach { row ->
                        put(row.pid!!, row)
                    }
                }
                var tick = 0
                var backgroundIndex = 0
                var dtcs: List<String> = emptyList()

                fun currentRows(): List<Row> =
                    dtcs.map { Row("Stored fault code", it, true) } +
                        latestRows.values.sortedBy { it.pid }

                while (running && !ObdState.scanning) {
                    val refreshDtcs = tick % 10 == 0
                    tick++
                    val rpmRows = Monitor.rows(
                        listOf(0x0C),
                        { pid -> if (ObdState.scanning) null else e.readPidExchange(pid) },
                        dtcs,
                    )
                    rpmRows.filter { it.pid != null }.forEach { row ->
                        latestRows[row.pid!!] = row
                    }
                    if (ObdState.scanning) break
                    ObdState.update(
                        newStatus = "Refreshing live engine data",
                        newRows = currentRows(),
                        newSensorProgress = SensorProgress(
                            (1 + backgroundIndex).coerceAtMost(supported.size),
                            supported.size,
                        ),
                        newSensorSamples = rpmRows,
                    )
                    if (refreshDtcs && !ObdState.scanning) dtcs = e.readDtcs()
                    if (ObdState.scanning) break

                    val priorityRows = Monitor.rows(
                        priority.filterNot { it == 0x0C },
                        { pid -> if (ObdState.scanning) null else e.readPidExchange(pid) },
                        dtcs,
                    )
                    priorityRows.filter { it.pid != null }.forEach { row ->
                        latestRows[row.pid!!] = row
                    }
                    if (ObdState.scanning) break
                    if (background.isNotEmpty()) {
                        val prioritySnapshot = currentRows()
                        ObdState.update(
                            newStatus = "${prioritySnapshot.size} readings; refreshing live sensors",
                            newRows = prioritySnapshot,
                            newSensorProgress = SensorProgress(
                                (priority.size + backgroundIndex).coerceAtMost(supported.size),
                                supported.size,
                            ),
                            newSensorSamples = priorityRows,
                        )
                    }

                    val batchSize = minOf(BACKGROUND_PIDS_PER_TICK, background.size)
                    val batch = List(batchSize) {
                        background[backgroundIndex].also {
                            backgroundIndex = (backgroundIndex + 1) % background.size
                        }
                    }
                    val backgroundRows = Monitor.rows(
                        batch,
                        { pid -> if (ObdState.scanning) null else e.readPidExchange(pid) },
                        dtcs,
                    )
                    backgroundRows.filter { it.pid != null }.forEach { row ->
                        latestRows[row.pid!!] = row
                    }
                    if (ObdState.scanning) break

                    val backgroundCompleted =
                        if (background.isEmpty() || backgroundIndex == 0) {
                            background.size
                        } else {
                            backgroundIndex
                        }
                    val rows = currentRows()
                    logger.maybeLog(rows)
                    ObdState.update(
                        newStatus = "${rows.size} readings, ${rows.count { it.warning }} warnings",
                        newRows = rows,
                        newSensorProgress = SensorProgress(
                            (priority.size + backgroundCompleted).coerceAtMost(supported.size),
                            supported.size,
                        ),
                        newSensorSamples = backgroundRows,
                    )
                    sleep(POLL_INTERVAL_MS)
                }
                resumeAfterScan = running && ObdState.scanning
            } catch (ex: InterruptedException) {
                break
            } catch (ex: Exception) {
                // Car off, adapter out of range, or connection dropped: try again later.
                if (ObdState.scanning) {
                    resumeAfterScan = true
                    ObdState.update(newStatus = "Scan active; retaining the last sensor readings")
                } else {
                    ObdState.update(
                        newStatus = "Waiting for car...",
                        newRows = emptyList(),
                        newSensorProgress = SensorProgress(0, 0),
                    )
                }
            } finally {
                elm?.close()
                if (adapterLockHeld) ObdState.adapterLock.unlock()
                if (running && ObdState.scanning) resumeAfterScan = true
                logger.close()
            }
            if (resumeAfterScan) continue@serviceLoop
            sleepBeforeReconnect(20_000)
        }
    }

    private fun sleepBeforeReconnect(durationMillis: Long) {
        val deadline = System.nanoTime() + durationMillis * 1_000_000L
        while (running && !ObdState.scanning) {
            val remainingMillis = (deadline - System.nanoTime()) / 1_000_000L
            if (remainingMillis <= 0) return
            sleep(minOf(remainingMillis, 250L))
        }
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            running = running && !Thread.currentThread().isInterrupted
        }
    }

    companion object {
        const val ACTION_STOP = "com.example.obdalerts.STOP"
        private const val BACKGROUND_PIDS_PER_TICK = 3
        private const val POLL_INTERVAL_MS = 250L

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ObdService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ObdService::class.java).setAction(ACTION_STOP))
        }
    }
}
