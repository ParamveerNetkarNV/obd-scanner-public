package com.example.obdalerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var body: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var mode = Monitor.Mode.ALL
    private val listener: () -> Unit = { ui.post { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (12 * resources.displayMetrics.density).toInt()

        status = TextView(this).apply { textSize = 15f }
        body = TextView(this).apply { textSize = 14f; typeface = Typeface.MONOSPACE }

        val filters = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(filterButton("All", Monitor.Mode.ALL))
            addView(filterButton("Warnings", Monitor.Mode.WARNINGS))
            addView(filterButton("Others", Monitor.Mode.OTHERS))
        }
        val scroll = ScrollView(this).apply { addView(body) }

        val chooseBtn = Button(this).apply {
            text = "Choose OBD adapter (auto-connect)"
            setOnClickListener { requestPermissionsThenPick() }
        }
        val stopBtn = Button(this).apply {
            text = "Stop auto-connect"
            setOnClickListener { ObdService.stop(this@MainActivity) }
        }
        val shareBtn = Button(this).apply {
            text = "Share today's log"
            setOnClickListener { shareToday() }
        }

        val scanBtn = Button(this).apply {
            text = "Scan car modules (read-only)"
            setOnClickListener { confirmScan() }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(chooseBtn)
            addView(stopBtn)
            addView(shareBtn)
            addView(scanBtn)
            addView(filters)
            addView(status)
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })

        Thread { SensorLogger(this).pruneOlderThan(30) }.start()

        // If auto-connect was already set up, make sure the service is running.
        if (Prefs.auto(this) && hasPermissions()) ObdService.start(this)
    }

    override fun onStart() {
        super.onStart()
        ObdState.addListener(listener)
        render()
    }

    override fun onStop() {
        ObdState.removeListener(listener)
        super.onStop()
    }

    private fun filterButton(label: String, m: Monitor.Mode): Button =
        Button(this).apply {
            text = label
            setOnClickListener { mode = m; render() }
        }

    private fun render() {
        val all = ObdState.rows
        val rows = Monitor.filter(all, mode)
        status.text = ObdState.status
        body.text = if (rows.isEmpty()) {
            "Nothing to show"
        } else {
            rows.joinToString("\n") { r ->
                (if (r.warning) "! " else "  ") + "%-28s %s".format(r.name, r.value)
            }
        }
    }

    private fun shareToday() {
        val file = SensorLogger(this).todayFile()
        if (!file.exists()) {
            status.text = "No log for today yet."
            return
        }
        shareFile(file, "text/csv")
    }

    private fun shareFile(file: java.io.File, mime: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share"))
    }

    private fun confirmScan() {
        val address = Prefs.adapter(this)
        if (address == null || !hasPermissions()) {
            status.text = "Choose your adapter first (top button)."
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Scan car modules")
            .setMessage(
                "Read-only. Park the car, switch the ignition on, keep the engine off. " +
                    "The scan takes about 3 minutes and tests which modules (ABS, airbag, gearbox) answer. " +
                    "Nothing is changed or cleared."
            )
            .setPositiveButton("Start") { _, _ -> startScan(address) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun startScan(address: String) {
        ObdState.scanning = true
        status.text = "Scanning... keep the phone near the adapter"
        Thread {
            var elm: Elm327? = null
            try {
                Thread.sleep(4000) // let the background service release the adapter
                val adapter = getSystemService(BluetoothManager::class.java).adapter
                val e = Elm327(adapter.getRemoteDevice(address))
                e.connect()
                elm = e
                val report = ModuleScan.run(e) { msg -> ui.post { status.text = msg } }
                val dir = java.io.File(filesDir, "logs").apply { mkdirs() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                val file = java.io.File(dir, "scan-$stamp.txt")
                file.writeText(report.text)
                ui.post {
                    status.text = "Scan done: ${report.hits} module(s) replied"
                    shareFile(file, "text/plain")
                }
            } catch (ex: Exception) {
                ui.post { status.text = "Scan error: ${ex.message}" }
            } finally {
                elm?.close()
                ObdState.scanning = false
            }
        }.start()
    }

    private fun neededPermissions(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) list += Manifest.permission.BLUETOOTH_CONNECT
        else list += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        return list.toTypedArray()
    }

    private fun hasPermissions(): Boolean =
        neededPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun requestPermissionsThenPick() {
        if (hasPermissions()) pickDevice() else requestPermissions(neededPermissions(), 1)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        if (hasPermissions()) pickDevice() else status.text = "Permission denied"
    }

    @SuppressLint("MissingPermission")
    private fun pickDevice() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices = adapter?.bondedDevices?.toList().orEmpty()
        if (devices.isEmpty()) {
            status.text = "No paired devices. Pair the adapter in Android Bluetooth settings first."
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Select your OBD adapter")
            .setItems(devices.map { "${it.name} (${it.address})" }.toTypedArray()) { _, i ->
                Prefs.save(this, devices[i].address, true)
                ObdService.start(this)
                status.text = "Auto-connect on for ${devices[i].name}"
            }
            .show()
    }
}
