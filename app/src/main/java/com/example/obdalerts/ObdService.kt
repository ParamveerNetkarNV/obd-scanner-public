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
        while (running) {
            if (ObdState.scanning) {
                sleep(2_000)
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
            var elm: Elm327? = null
            try {
                ObdState.update(
                    newStatus = "Waiting for car...",
                    newRows = emptyList(),
                    newSensorProgress = SensorProgress(0, 0),
                )
                val adapter = getSystemService(BluetoothManager::class.java).adapter
                if (adapter == null || !adapter.isEnabled) {
                    ObdState.update(
                        newStatus = "Bluetooth is off",
                        newSensorProgress = SensorProgress(0, 0),
                    )
                    sleep(15_000)
                    continue
                }
                val e = Elm327(adapter.getRemoteDevice(address))
                e.connect()
                elm = e
                ObdState.resetSensorSession()
                val advertisedPids = e.readSupportedPids()
                val supported = Monitor.pidsToRead(advertisedPids)
                ObdState.update(
                    newStatus = "Connected. ${advertisedPids.size} supported PIDs; " +
                        "polling ${supported.size} readings including key live sensors."
                )

                var tick = 0
                var dtcs: List<String> = emptyList()
                while (running && !ObdState.scanning) {
                    if (tick % 10 == 0) dtcs = e.readDtcs()
                    tick++
                    val progressStep = (supported.size / 20).coerceAtLeast(1)
                    val rows = Monitor.rows(
                        supported,
                        { pid -> e.readPidExchange(pid) },
                        dtcs,
                    ) { completed, total ->
                        if (completed % progressStep == 0 || completed == total) {
                            ObdState.update(newSensorProgress = SensorProgress(completed, total))
                        }
                    }
                    logger.maybeLog(rows)
                    ObdState.update(
                        newStatus = "${rows.size} readings, ${rows.count { it.warning }} warnings",
                        newRows = rows,
                        newSensorProgress = SensorProgress(supported.size, supported.size),
                    )
                    sleep(500)
                }
            } catch (ex: InterruptedException) {
                break
            } catch (ex: Exception) {
                // Car off, adapter out of range, or connection dropped: try again later.
                ObdState.update(
                    newStatus = "Waiting for car...",
                    newRows = emptyList(),
                    newSensorProgress = SensorProgress(0, 0),
                )
            } finally {
                elm?.close()
                logger.close()
            }
            sleep(20_000)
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

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ObdService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ObdService::class.java).setAction(ACTION_STOP))
        }
    }
}
