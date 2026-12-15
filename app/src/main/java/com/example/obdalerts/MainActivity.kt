package com.example.obdalerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class MainActivity : Activity() {

    private data class DiscoveryTarget(
        val component: String,
        val sequence: List<String>,
        val safetyInstructions: String,
    )

    private data class DiscoverySession(
        val address: String,
        val target: DiscoveryTarget,
        val phases: MutableList<CanSignalPhase> = mutableListOf(),
        var canMonitoringAvailable: Boolean = true,
    )

    private data class CanCaptureResult(
        val frameCount: Int,
        val monitorUnavailable: Boolean = false,
    )

    private lateinit var connectionText: TextView
    private lateinit var connectionDot: TextView
    private lateinit var readingsCount: TextView
    private lateinit var sensorProgressLabel: TextView
    private lateinit var sensorProgressBar: ProgressBar
    private lateinit var activeAlertSummary: TextView
    private lateinit var activeAlertsContainer: LinearLayout
    private lateinit var speedGauge: SpeedGauge
    private lateinit var voltageChart: VoltageChart
    private lateinit var voltageValue: TextView
    private lateinit var rpmTrend: TrendChart
    private lateinit var pedalTrend: TrendChart
    private lateinit var readingsContainer: LinearLayout
    private lateinit var warningCount: TextView
    private val metricCards = mutableMapOf<String, MetricCard>()
    private val voltageHistory = ArrayDeque<Float>()
    private val rpmHistory = ArrayDeque<Float>()
    private val pedalHistory = ArrayDeque<Float>()
    private val lastTrendSampleAt = mutableMapOf<String, Long>()
    private val filterButtons = mutableListOf<Pair<TextView, Monitor.Mode>>()
    private val ui = Handler(Looper.getMainLooper())
    private var scanProgressDialog: ProgressDialog? = null
    private var mode = Monitor.Mode.ALL
    private var renderedRows: List<Row>? = null
    private var renderedRowsVersion = -1L
    private var renderedMode: Monitor.Mode? = null
    private var discoverySession: DiscoverySession? = null
    private var captureProgressLabel = "Capturing CAN traffic"
    private val listener: () -> Unit = { ui.post { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = Color.rgb(11, 18, 32)
        window.navigationBarColor = Color.rgb(11, 18, 32)
        window.decorView.systemUiVisibility = 0

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }

        content.addView(buildHeader())
        content.addView(buildConnectionCard(), marginParams(bottom = 16))
        content.addView(buildActiveAlertsCard(), marginParams(bottom = 12))
        content.addView(buildSensorProgressCard(), marginParams(bottom = 12))
        content.addView(buildSpeedCard(), marginParams(bottom = 12))
        content.addView(buildMetricGrid(), marginParams(bottom = 18))
        content.addView(buildTrendCharts(), marginParams(bottom = 18))
        content.addView(buildVoltageCard(), marginParams(bottom = 18))
        content.addView(buildActions(), marginParams(bottom = 20))
        content.addView(buildReadingsSection(), marginParams(bottom = 20))
        setContentView(scroll)

        Thread { SensorLogger(this).pruneOlderThan(30) }.start()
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

    private fun buildHeader(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), dp(18), dp(4), dp(18))
        addView(label("OBD ALERTS", 22f, Color.WHITE, true))
        addView(label("LIVE VEHICLE MONITOR", 11f, MUTED, true).apply {
            letterSpacing = 0.12f
            setPadding(0, dp(3), 0, 0)
        })
        addView(label("Tap a graph, gauge or reading for OBD details", 10f, MUTED).apply {
            setPadding(0, dp(5), 0, 0)
        })
    }

    private fun buildVoltageCard(): View = card().apply {
        orientation = LinearLayout.VERTICAL
        setOnClickListener { showSensorDetails(0x42) }
        val heading = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("CONTROL MODULE VOLTAGE", 12f, MUTED, true), LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ))
            voltageValue = label("-- V", 20f, Color.WHITE, true).apply {
                setOnClickListener { showSensorDetails(0x42) }
            }
            addView(voltageValue)
        }
        addView(heading)
        addView(label("Live voltage trend · last 60 ECU readings", 11f, MUTED).apply {
            setPadding(0, dp(4), 0, 0)
        })
        voltageChart = VoltageChart(this@MainActivity).apply {
            setOnClickListener { showSensorDetails(0x42) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(145),
            ).apply { topMargin = dp(8) }
        }
        addView(voltageChart)
    }

    private fun buildConnectionCard(): View {
        connectionText = label("Not connected", 14f, Color.WHITE, true)
        connectionDot = label("●", 16f, MUTED, true)
        readingsCount = label("Waiting for vehicle data", 12f, MUTED)
        return card().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(connectionDot, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
            val textColumn = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(connectionText)
                addView(readingsCount.apply { setPadding(0, dp(3), 0, 0) })
            }
            addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            warningCount = label("0\nWARNINGS", 11f, GREEN, true).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            }
            addView(warningCount, LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun buildActiveAlertsCard(): View = card().apply {
        orientation = LinearLayout.VERTICAL
        addView(label("LIVE ALERTS", 11f, MUTED, true))
        activeAlertSummary = label("Waiting for ECU data", 13f, TEXT, true).apply {
            setPadding(0, dp(7), 0, dp(4))
        }
        addView(activeAlertSummary)
        activeAlertsContainer = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
        }
        addView(activeAlertsContainer)
    }

    private fun buildSensorProgressCard(): View = card().apply {
        orientation = LinearLayout.VERTICAL
        val heading = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("LIVE SENSOR SWEEP", 11f, MUTED, true), LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ))
        }
        addView(heading)
        sensorProgressLabel = label("Waiting for ECU data", 11f, TEXT).apply {
            setPadding(0, dp(5), 0, 0)
        }
        addView(sensorProgressLabel)
        sensorProgressBar = ProgressBar(
            this@MainActivity,
            null,
            android.R.attr.progressBarStyleHorizontal,
        ).apply {
            isIndeterminate = false
            max = 100
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(SURFACE_LIGHT)
        }
        addView(sensorProgressBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(7),
        ).apply { topMargin = dp(10) })
    }

    private inner class VoltageChart(context: android.content.Context) : View(context) {
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SURFACE_LIGHT
            strokeWidth = dp(1).toFloat()
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MUTED
            textSize = dp(10).toFloat()
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ACCENT
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(45, 42, 155, 232)
            style = Paint.Style.FILL
        }
        private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
        private var samples: List<Float> = emptyList()

        fun update(values: List<Float>, warning: Boolean) {
            samples = values
            val color = if (warning) AMBER else ACCENT
            linePaint.color = color
            pointPaint.color = color
            fillPaint.color = Color.argb(
                45,
                Color.red(color),
                Color.green(color),
                Color.blue(color),
            )
            contentDescription = if (samples.isEmpty()) {
                "No voltage samples yet"
            } else {
                "Voltage history chart, ${samples.size} " +
                    if (samples.size == 1) "sample" else "samples"
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = dp(34).toFloat()
            val right = width - dp(5).toFloat()
            val top = dp(8).toFloat()
            val bottom = height - dp(15).toFloat()
            if (right <= left || bottom <= top) return

            val gridValues = floatArrayOf(16f, 14f, 12f, 10f)
            gridValues.forEachIndexed { index, value ->
                val y = top + (bottom - top) * index / (gridValues.size - 1)
                canvas.drawLine(left, y, right, y, gridPaint)
                canvas.drawText("${value.toInt()}V", 0f, y + dp(4), labelPaint)
            }
            if (samples.isEmpty()) {
                labelPaint.textAlign = Paint.Align.CENTER
                canvas.drawText("Waiting for voltage readings", (left + right) / 2f, (top + bottom) / 2f, labelPaint)
                labelPaint.textAlign = Paint.Align.LEFT
                return
            }

            val line = Path()
            val fill = Path()
            samples.forEachIndexed { index, sample ->
                val x = if (samples.size == 1) {
                    (left + right) / 2f
                } else {
                    left + (right - left) * index / (samples.size - 1)
                }
                val y = bottom - (sample.coerceIn(10f, 16f) - 10f) / 6f * (bottom - top)
                if (index == 0) {
                    line.moveTo(x, y)
                    fill.moveTo(x, bottom)
                    fill.lineTo(x, y)
                } else {
                    line.lineTo(x, y)
                    fill.lineTo(x, y)
                }
                if (index == samples.lastIndex) fill.lineTo(x, bottom)
            }
            fill.close()
            canvas.drawPath(fill, fillPaint)
            canvas.drawPath(line, linePaint)
            val last = samples.last()
            val lastY = bottom - (last.coerceIn(10f, 16f) - 10f) / 6f * (bottom - top)
            val lastX = if (samples.size == 1) (left + right) / 2f else right
            canvas.drawCircle(lastX, lastY, dp(4).toFloat(), pointPaint)
        }
    }

    private inner class TrendChart(
        context: android.content.Context,
        private val chartName: String,
        private val maxValue: Float,
        private val unit: String,
        color: Int,
    ) : View(context) {
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = SURFACE_LIGHT
            strokeWidth = dp(1).toFloat()
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = MUTED
            textSize = dp(9).toFloat()
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.argb(35, Color.red(color), Color.green(color), Color.blue(color))
        }
        private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private var samples: List<Float> = emptyList()

        fun update(values: List<Float>) {
            samples = values
            contentDescription = if (samples.isEmpty()) {
                "$chartName trend unavailable: no readings yet"
            } else {
                val latest = "%.0f".format(java.util.Locale.US, samples.last())
                "$chartName trend, ${samples.size} " +
                    "${if (samples.size == 1) "sample" else "samples"}, latest $latest $unit"
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = dp(28).toFloat()
            val right = width - dp(4).toFloat()
            val top = dp(8).toFloat()
            val bottom = height - dp(10).toFloat()
            if (right <= left || bottom <= top) return

            for (index in 0..2) {
                val y = top + (bottom - top) * index / 2f
                canvas.drawLine(left, y, right, y, gridPaint)
                val value = maxValue * (2 - index) / 2f
                val tick = if (unit == "rpm") {
                    if (value == 0f) "0" else "${(value / 1000).toInt()}k"
                } else {
                    "${value.toInt()}$unit"
                }
                canvas.drawText(tick, 0f, y + dp(3), labelPaint)
            }
            if (samples.isEmpty()) {
                labelPaint.textAlign = Paint.Align.CENTER
                canvas.drawText(
                    "No readings yet",
                    (left + right) / 2f,
                    (top + bottom) / 2f,
                    labelPaint,
                )
                labelPaint.textAlign = Paint.Align.LEFT
                return
            }

            val line = Path()
            val fill = Path()
            samples.forEachIndexed { index, sample ->
                val x = if (samples.size == 1) {
                    (left + right) / 2f
                } else {
                    left + (right - left) * index / (samples.size - 1)
                }
                val y = bottom -
                    sample.coerceIn(0f, maxValue) / maxValue * (bottom - top)
                if (index == 0) {
                    line.moveTo(x, y)
                    fill.moveTo(x, bottom)
                    fill.lineTo(x, y)
                } else {
                    line.lineTo(x, y)
                    fill.lineTo(x, y)
                }
                if (index == samples.lastIndex) fill.lineTo(x, bottom)
            }
            fill.close()
            canvas.drawPath(fill, fillPaint)
            canvas.drawPath(line, linePaint)
            val last = samples.last()
            val lastY = bottom - last.coerceIn(0f, maxValue) / maxValue * (bottom - top)
            val lastX = if (samples.size == 1) (left + right) / 2f else right
            canvas.drawCircle(lastX, lastY, dp(3).toFloat(), pointPaint)
        }
    }

    private fun buildSpeedCard(): View {
        val panel = card().apply {
            orientation = LinearLayout.VERTICAL
            setOnClickListener { showSensorDetails(0x0D) }
            addView(label("VEHICLE SPEED", 12f, MUTED, true))
            speedGauge = SpeedGauge(this@MainActivity).apply {
                setOnClickListener { showSensorDetails(0x0D) }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(190),
                ).apply { topMargin = dp(4) }
            }
            addView(speedGauge)
            addView(label("Live speed from your vehicle ECU", 11f, MUTED).apply {
                gravity = Gravity.CENTER
            })
        }
        return panel
    }

    private fun buildMetricGrid(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label("LIVE ENGINE & PEDAL POSITION", 12f, MUTED, true).apply {
            setPadding(dp(2), 0, 0, dp(8))
        })
        val firstRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        val secondRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        firstRow.addView(metricCard("Engine RPM", "rpm", 8000f), weightedParams())
        firstRow.addView(metricCard("Pedal position", "%", 100f), weightedParams().apply {
            leftMargin = dp(10)
        })
        secondRow.addView(metricCard("Coolant temperature", "°C", 130f), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        val thirdRow = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(metricCard("Fuel level", "%", 100f), weightedParams())
            addView(metricCard("Engine load", "%", 100f), weightedParams().apply {
                leftMargin = dp(10)
            })
        }
        addView(firstRow)
        addView(secondRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) })
        addView(thirdRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) })
    }

    private fun metricCard(name: String, unit: String, max: Float): View {
        val metric = MetricCard(this, name, unit, max)
        metricCards[name] = metric
        return metric
    }

    private fun buildTrendCharts(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        rpmTrend = TrendChart(this@MainActivity, "Engine RPM", 8000f, "rpm", ACCENT)
        pedalTrend = TrendChart(this@MainActivity, "Pedal position", 100f, "%", GREEN)
        rpmTrend.setOnClickListener { showSensorDetails(0x0C) }
        pedalTrend.setOnClickListener {
            showSensorDetails(
                ObdState.rows.firstOrNull { it.name.startsWith("Pedal position sensor") }?.pid
                    ?: 0x49,
            )
        }
        val rpmCard = trendCard("ENGINE RPM TREND", rpmTrend).apply {
            setOnClickListener { showSensorDetails(0x0C) }
        }
        val pedalCard = trendCard("PEDAL POSITION TREND", pedalTrend).apply {
            setOnClickListener {
                showSensorDetails(
                    ObdState.rows.firstOrNull { it.name.startsWith("Pedal position sensor") }?.pid
                        ?: 0x49,
                )
            }
        }
        addView(rpmCard, weightedParams())
        addView(pedalCard, weightedParams().apply {
            leftMargin = dp(10)
        })
    }

    private fun trendCard(title: String, chart: TrendChart): LinearLayout = card().apply {
        orientation = LinearLayout.VERTICAL
        addView(label(title, 10f, MUTED, true))
        addView(label("Last 60 live samples", 9f, MUTED).apply {
            setPadding(0, dp(3), 0, 0)
        })
        chart.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(116),
        ).apply { topMargin = dp(6) }
        addView(chart)
    }

    private fun buildActions(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label("QUICK ACTIONS", 12f, MUTED, true).apply {
            setPadding(dp(2), 0, 0, dp(8))
        })
        val firstRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        firstRow.addView(actionButton("Choose OBD adapter") { requestPermissionsThenPick() }, weightedParams())
        firstRow.addView(actionButton("Scan modules") { confirmScan() }, weightedParams().apply {
            leftMargin = dp(8)
        })
        val secondRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        secondRow.addView(actionButton("Share today's logs") { shareToday() }, weightedParams())
        secondRow.addView(actionButton("Stop auto-connect") {
            ObdService.stop(this@MainActivity)
        }, weightedParams().apply { leftMargin = dp(8) })
        val thirdRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        thirdRow.addView(actionButton("Capture CAN") { confirmCanCapture() }, weightedParams())
        thirdRow.addView(actionButton("Warning history") { showWarningHistory() }, weightedParams().apply {
            leftMargin = dp(8)
        })
        val fourthRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        fourthRow.addView(actionButton("Discover signals") { chooseDiscoveryTarget() }, weightedParams())
        fourthRow.addView(
            actionButton("360° Vehicle View") {
                startActivity(Intent(this@MainActivity, Vehicle360Activity::class.java))
            },
            weightedParams().apply { leftMargin = dp(8) },
        )
        addView(firstRow)
        addView(secondRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) })
        addView(thirdRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) })
        addView(fourthRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) })
    }

    private fun buildReadingsSection(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val heading = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("ALL LIVE DATA", 15f, Color.WHITE, true), LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ))
            addView(label("Tap a reading for its PID and ECU messages", 10f, MUTED))
        }
        addView(heading)
        val filters = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(10))
            addView(filterButton("All", Monitor.Mode.ALL))
            addView(filterButton("Warnings", Monitor.Mode.WARNINGS), marginParams(left = 7))
            addView(filterButton("Other", Monitor.Mode.OTHERS), marginParams(left = 7))
        }
        addView(filters)
        readingsContainer = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
        }
        addView(readingsContainer)
    }

    private fun actionButton(text: String, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(SURFACE_LIGHT, 12)
            minHeight = dp(48)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { action() }
        }

    private fun filterButton(text: String, selectedMode: Monitor.Mode): TextView =
        label(text, 12f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(8), dp(13), dp(8))
            setOnClickListener {
                mode = selectedMode
                render()
            }
            filterButtons += this to selectedMode
        }

    private fun render() {
        val all = ObdState.rows
        val rowsVersion = ObdState.rowsVersion
        val newSensorSample = all.isNotEmpty() && renderedRowsVersion != rowsVersion
        val connected = all.isNotEmpty() ||
            ObdState.status.startsWith("Connected", ignoreCase = true) ||
            ObdState.status.contains("readings", ignoreCase = true)
        val rpm = all.firstOrNull { it.name == "Engine RPM" }?.numericValue()
        connectionText.text = if (ObdState.scanning) {
            "SCAN ACTIVE · LIVE POLLING PAUSED"
        } else {
            when {
                connected && rpm != null && rpm > 0f -> "ENGINE RUNNING"
                connected && rpm != null -> "ENGINE OFF"
                connected -> "ADAPTER CONNECTED"
                ObdState.status == "Stopped" -> "Monitoring stopped"
                else -> ObdState.status
            }
        }
        connectionDot.setTextColor(
            if (ObdState.scanning) ACCENT
            else if (connected && rpm != null && rpm > 0f) GREEN
            else if (connected) ACCENT
            else MUTED,
        )
        readingsCount.text = if (ObdState.scanning) {
            "Showing last readings · live updates resume when scan ends"
        } else if (connected) {
            "${all.size} live readings available"
        } else {
            "Choose your paired adapter to start"
        }
        val sensorProgress = ObdState.sensorProgress
        val returnedSensors = all.count { it.name != "Stored fault code" }
        sensorProgressBar.isIndeterminate = ObdState.scanning
        sensorProgressLabel.text = when {
            ObdState.scanning -> "Sensor refresh paused while the adapter scans"
            !connected -> "Connect your paired adapter to begin"
            sensorProgress.total == 0 -> "ECU has not reported supported sensor PIDs"
            sensorProgress.completed >= sensorProgress.total ->
                "Cycle complete · $returnedSensors readings from ${sensorProgress.total} PIDs"
            else -> {
                val percent = sensorProgress.completed * 100 / sensorProgress.total
                "Reading PIDs ${sensorProgress.completed}/${sensorProgress.total} ($percent%) · " +
                    "$returnedSensors readings in last cycle"
            }
        }
        sensorProgressBar.progress = if (connected && sensorProgress.total > 0) {
            (sensorProgress.completed * 100 / sensorProgress.total).coerceIn(0, 100)
        } else {
            0
        }
        val warningTotal = all.count { it.warning }
        warningCount.text = "$warningTotal\n${if (warningTotal == 1) "WARNING" else "WARNINGS"}"
        warningCount.setTextColor(if (warningTotal > 0) AMBER else GREEN)
        renderActiveAlerts(all, connected, warningTotal)

        val speed = all.firstOrNull { it.name == "Vehicle speed" }
        val speedValue = speed?.numericValue()
        speedGauge.update(speedValue, speed?.value?.substringAfter(' ')?.trim().orEmpty())
        metricCards["Engine RPM"]?.update(all.firstOrNull { it.name == "Engine RPM" })
        metricCards["Coolant temperature"]?.update(all.firstOrNull { it.name == "Coolant temperature" })
        metricCards["Fuel level"]?.update(all.firstOrNull { it.name == "Fuel level" })
        metricCards["Engine load"]?.update(all.firstOrNull { it.name == "Engine load" })
        metricCards["Pedal position"]?.update(
            all.firstOrNull { it.name.startsWith("Pedal position sensor") },
        )
        val voltage = all.firstOrNull { it.name == "Control module voltage" }
        if (newSensorSample) {
            addFreshSample("voltage", voltage, voltageHistory, rowsVersion)
            addFreshSample(
                "rpm",
                all.firstOrNull { it.name == "Engine RPM" },
                rpmHistory,
                rowsVersion,
            )
            addFreshSample(
                "pedal",
                all.firstOrNull { it.name.startsWith("Pedal position sensor") },
                pedalHistory,
                rowsVersion,
            )
        }
        if (!connected) {
            voltageHistory.clear()
            rpmHistory.clear()
            pedalHistory.clear()
            lastTrendSampleAt.clear()
        }
        voltageValue.text = voltage?.value ?: "-- V"
        voltageValue.contentDescription = if (voltage == null) {
            "Control module voltage unavailable"
        } else {
            "Control module voltage ${voltage.value}"
        }
        voltageValue.setTextColor(if (voltage?.warning == true) AMBER else Color.WHITE)
        voltageChart.update(voltageHistory.toList(), voltage?.warning == true)
        rpmTrend.update(rpmHistory.toList())
        pedalTrend.update(pedalHistory.toList())

        filterButtons.forEach { (button, selected) ->
            button.background = rounded(if (selected == mode) ACCENT else SURFACE, 18)
            button.setTextColor(if (selected == mode) Color.WHITE else MUTED)
        }
        if (renderedRowsVersion != rowsVersion || renderedMode != mode) {
            if (renderedMode != mode || !sameDisplayedRows(renderedRows, all)) {
                renderRows(Monitor.filter(all, mode))
            }
            renderedRows = all.toList()
            renderedRowsVersion = rowsVersion
            renderedMode = mode
        }
    }

    private fun renderActiveAlerts(rows: List<Row>, connected: Boolean, warningTotal: Int) {
        activeAlertsContainer.removeAllViews()
        if (!connected) {
            activeAlertSummary.text = if (ObdState.scanning) {
                "Scan active · no previous live readings to display"
            } else {
                "Connect the OBD adapter to check for alerts"
            }
            activeAlertSummary.setTextColor(MUTED)
            return
        }
        val warnings = rows.filter { it.warning }
        if (warnings.isEmpty()) {
            activeAlertSummary.text = if (ObdState.scanning) {
                "Scan active · showing the last live alert check"
            } else if (rows.isEmpty()) {
                "Waiting for live ECU readings"
            } else {
                "No active alerts in the latest ECU readings"
            }
            activeAlertSummary.setTextColor(if (rows.isEmpty()) MUTED else GREEN)
            return
        }

        activeAlertSummary.text = if (ObdState.scanning) {
            "$warningTotal last-known ${if (warningTotal == 1) "alert" else "alerts"} · live polling paused"
        } else {
            "$warningTotal active ${if (warningTotal == 1) "alert" else "alerts"} · review below"
        }
        activeAlertSummary.setTextColor(if (ObdState.scanning) MUTED else AMBER)
        warnings.take(4).forEach { row ->
            val description = when {
                row.name == "Stored fault code" ->
                    "The engine computer has stored fault code ${row.value}."
                else ->
                    "This reading crossed the app's alert threshold. It is a warning, not a diagnosis."
            }
            activeAlertsContainer.addView(label(
                "⚠  ${row.name}: ${row.value}\n    $description",
                12f,
                AMBER,
            ).apply {
                contentDescription = "Active alert: ${row.name}, ${row.value}. $description"
                setPadding(0, dp(5), 0, dp(4))
                setOnClickListener { showRowDetails(row) }
            })
        }
        if (warnings.size > 4) {
            activeAlertsContainer.addView(label(
                "Plus ${warnings.size - 4} more active alerts in All live data",
                11f,
                MUTED,
            ).apply { setPadding(0, dp(4), 0, 0) })
        }
    }

    private fun sameDisplayedRows(previous: List<Row>?, current: List<Row>): Boolean =
        previous != null &&
            previous.size == current.size &&
            previous.zip(current).all { (old, new) ->
                old.name == new.name &&
                    old.value == new.value &&
                    old.warning == new.warning &&
                    old.pid == new.pid
            }

    private fun addSample(history: ArrayDeque<Float>, value: Float) {
        history.addLast(value)
        while (history.size > 60) history.removeFirst()
    }

    private fun addFreshSample(
        key: String,
        row: Row?,
        history: ArrayDeque<Float>,
        fallbackVersion: Long,
    ) {
        val value = row?.numericValue() ?: return
        val sampleAt = row.exchange?.capturedAtMillis ?: fallbackVersion
        if (lastTrendSampleAt[key] == sampleAt) return
        lastTrendSampleAt[key] = sampleAt
        addSample(history, value)
    }

    private fun renderRows(rows: List<Row>) {
        readingsContainer.removeAllViews()
        if (rows.isEmpty()) {
            val empty = card().apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(label(
                    if (ObdState.rows.isEmpty()) "No live data yet" else "No readings in this filter",
                    15f,
                    Color.WHITE,
                    true,
                ).apply { gravity = Gravity.CENTER })
                addView(label(
                    if (ObdState.rows.isEmpty()) {
                        "Connect your OBD adapter and turn the ignition on."
                    } else {
                        "Try another filter to see the other ECU readings."
                    },
                    12f,
                    MUTED,
                ).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
            }
            readingsContainer.addView(empty)
            return
        }
        rows.groupBy(::sectionFor).forEach { (section, sectionRows) ->
            readingsContainer.addView(label(section, 11f, ACCENT, true).apply {
                setPadding(dp(2), dp(12), dp(2), dp(6))
            })
            sectionRows.forEachIndexed { index, row ->
                val rowCard = card().apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setOnClickListener { showRowDetails(row) }
                    val accent = View(this@MainActivity).apply {
                        background = rounded(if (row.warning) AMBER else ACCENT, 3)
                    }
                    addView(accent, LinearLayout.LayoutParams(dp(3), dp(34)).apply {
                        rightMargin = dp(12)
                    })
                    addView(label(row.name, 13f, Color.WHITE, row.warning), LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ))
                    addView(label(row.value, 13f, if (row.warning) AMBER else TEXT, true).apply {
                        gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    })
                }
                readingsContainer.addView(rowCard, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) topMargin = dp(6)
                })
            }
        }
    }

    private fun sectionFor(row: Row): String {
        val name = row.name.lowercase()
        return when {
            name == "stored fault code" -> "DIAGNOSTIC TROUBLE CODES"
            name.startsWith("unmapped standard pid") -> "OTHER ECU DATA"
            name.contains("pedal position") || name.contains("accelerator") || name.contains("throttle") ||
                name.contains("intake") || name.contains("airflow") ||
                name.contains("air flow") || name.contains("egr") ||
                name.contains("manifold") -> "AIR & THROTTLE"
            name.contains("fuel") || name.contains("trim") || name.contains("evaporative") ||
                name.contains("ethanol") -> "FUEL & EMISSIONS"
            name.contains("temperature") || name.contains("temp") -> "TEMPERATURES"
            name.contains("voltage") || name.contains("pressure") || name.contains("distance") ||
                name.contains("time") || name.contains("warm-up") ||
                name.contains("battery") -> "VEHICLE & ELECTRICAL"
            else -> "ENGINE & PERFORMANCE"
        }
    }

    private fun Row.numericValue(): Float? =
        value.substringBefore(' ').toFloatOrNull()

    private fun shareToday() {
        val files = SensorLogger(this).todayFiles()
        if (files.isEmpty()) {
            connectionText.text = "No logs for today yet"
            return
        }
        shareFiles(files)
    }

    private fun showWarningHistory() {
        val logger = SensorLogger(this)
        val events = logger.recentWarnings()
        val history = TextView(this).apply {
            text = events.joinToString("\n").ifEmpty { "No warning events recorded yet." }
            textSize = 14f
            setTextColor(DIALOG_TEXT)
            typeface = Typeface.MONOSPACE
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        val content = ScrollView(this).apply { addView(history) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Warning history · last 30 days")
            .setView(content)
            .setPositiveButton("Close", null)
        val todayFile = logger.todayWarningsFile()
        if (todayFile.exists()) {
            dialog.setNeutralButton("Share today's alerts") { _, _ ->
                shareFile(todayFile, "text/plain")
            }
        }
        dialog.show()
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

    private fun shareFiles(files: List<java.io.File>) {
        val uris = ArrayList(files.map {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", it)
        })
        val clip = ClipData.newUri(contentResolver, files.first().name, uris.first())
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share today's logs"))
    }

    private fun pidForMetric(name: String): Int? = when (name) {
        "Pedal position" ->
            ObdState.rows.firstOrNull { it.name.startsWith("Pedal position sensor") }?.pid ?: 0x49
        else -> SensorCatalog.pidForName(name)
    }

    private fun formatPidRequest(request: String?, pid: Int): String =
        request?.chunked(2)?.joinToString(" ") ?: "01 %02X".format(pid)

    private fun showRowDetails(row: Row?) {
        if (row?.pid != null) {
            showSensorDetails(row.pid)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(row?.name ?: "Reading details")
            .setMessage(
                if (row?.name == "Stored fault code") {
                    "The engine computer has stored fault code ${row?.value}.\n\n" +
                        "This code confirms that the vehicle detected an issue, but it does not " +
                        "identify the cause by itself. A vehicle-specific code description and " +
                        "diagnosis are needed."
                } else {
                    row?.value ?: "No reading is available."
                }
            )
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showSensorDetails(pid: Int) {
        val sensor = SensorCatalog.byPid[pid]
        val row = ObdState.rows.firstOrNull { it.pid == pid }
        val history = ObdState.sensorHistory[pid].orEmpty()
        val latest = history.lastOrNull() ?: row?.exchange
        val title = sensor?.name ?: "Vehicle sensor"
        val text = TextView(this).apply {
            textSize = 14f
            setTextColor(DIALOG_TEXT)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(text)
        }
        var level = 1
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("Close", null)
            .setNeutralButton("Back", null)
            .setPositiveButton("More details", null)
            .create()

        fun renderLevel() {
            val decoded = latest?.let { exchange ->
                sensor?.let {
                    val value = it.decode(exchange.dataBytes.toIntArray())
                    "%.1f %s".format(java.util.Locale.US, value, it.unit)
                }
            }
            val currentValue = row?.value ?: decoded ?: "No ECU response captured yet"
            val isWarning = row?.warning ?: latest?.let { exchange ->
                sensor?.let { it.warn(it.decode(exchange.dataBytes.toIntArray())) }
            } ?: false
            val warningStatus = when {
                row == null && latest != null -> "No new response this cycle; showing the last reading"
                latest == null -> "The ECU has not returned this sensor yet"
                isWarning -> "Alert threshold crossed"
                else -> "No alert is active"
            }
            val valueLabel = if (row == null && latest != null) "Last reading" else "Current reading"
            text.typeface = Typeface.DEFAULT
            text.text = when (level) {
                1 -> buildString {
                    appendLine("LEVEL 1 · LIVE READING")
                    appendLine()
                    appendLine("$valueLabel: $currentValue")
                    appendLine("Status: $warningStatus")
                    appendLine()
                    appendLine("What this measures:")
                    appendLine(sensorExplanation(title))
                    if (isWarning) {
                        appendLine()
                        appendLine("This is an app alert based on the reported value, not a confirmed diagnosis.")
                    }
                    if (latest != null) {
                        appendLine()
                        append("Updated: ${formatExchangeTime(latest.capturedAtMillis)}")
                    }
                }
                else -> buildString {
                    appendLine("LEVEL 2 · MORE DETAILS")
                    appendLine()
                    appendLine("In plain language:")
                    appendLine(sensorExplanation(title))
                    appendLine()
                    appendLine("Reported by: vehicle engine computer")
                    appendLine("Sensor reference: OBD-II PID 0x%02X".format(java.util.Locale.US, pid))
                    appendLine("Reading request: ${formatPidRequest(latest?.request, pid)}")
                    appendLine("Status: $warningStatus")
                    if (latest != null) {
                        appendLine("Last updated: ${formatExchangeTime(latest.capturedAtMillis)}")
                        val recent = (if (history.isEmpty()) listOf(latest) else history)
                            .takeLast(5)
                            .joinToString("\n") { exchange ->
                                val value = sensor?.let {
                                    "%.1f %s".format(
                                        java.util.Locale.US,
                                        it.decode(exchange.dataBytes.toIntArray()),
                                        it.unit,
                                    )
                                } ?: exchange.dataBytes.joinToString(" ") { byte ->
                                    "%02X".format(java.util.Locale.US, byte)
                                }
                                "${formatExchangeTime(exchange.capturedAtMillis)} · $value"
                            }
                        appendLine()
                        appendLine("Recent readings:")
                        appendLine(recent)
                        appendLine()
                        appendLine("Raw ECU reply (optional troubleshooting detail):")
                        append(latest.rawResponse.ifBlank { "(empty response)" })
                    } else {
                        appendLine()
                        append("No reply has been received. This ECU may not provide this sensor over standard OBD-II.")
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                isEnabled = level > 1
                visibility = if (level > 1) View.VISIBLE else View.GONE
                this.text = "Back"
                setOnClickListener {
                    if (level > 1) {
                        level = 1
                        renderLevel()
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                visibility = if (level == 1) View.VISIBLE else View.GONE
                this.text = "More details"
                setOnClickListener {
                    if (level == 1) {
                        level = 2
                        renderLevel()
                    }
                }
            }
        }
        dialog.setOnShowListener { renderLevel() }
        dialog.show()
    }

    private fun sensorExplanation(name: String): String = when {
        name == "Engine RPM" ->
            "How fast the engine is turning, measured in revolutions per minute."
        name.startsWith("Pedal position") ->
            "How far the pedal position sensor is pressed: 0% is released and 100% is fully pressed."
        name == "Coolant temperature" ->
            "The temperature of the engine coolant. A sustained high value can indicate overheating."
        name == "Vehicle speed" ->
            "The vehicle speed reported by the engine computer."
        name == "Control module voltage" ->
            "The voltage supplied to the engine computer. Low readings can point to a battery or charging concern."
        name == "Fuel level" ->
            "The fuel level reported by the vehicle computer. The dashboard gauge may use a different scale or update rate."
        name == "Engine load" ->
            "How much of the engine's available capacity is currently being used."
        else ->
            "A live measurement reported by the vehicle computer. Availability and normal values vary by vehicle."
    }

    private fun formatExchangeTime(timeMillis: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
            .format(java.util.Date(timeMillis))

    private fun confirmScan() {
        val address = Prefs.adapter(this)
        if (address == null || !hasPermissions()) {
            connectionText.text = "Choose your adapter before scanning"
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
        if (ObdState.scanning) return
        ObdState.scanning = true
        ObdState.update(newStatus = "Module scan active; live sensor polling paused")
        connectionText.text = "Scanning modules..."
        showScanProgress()
        Thread {
            var elm: Elm327? = null
            var adapterLockHeld = false
            try {
                ui.post {
                    scanProgressDialog?.setMessage(
                        "Waiting for the live monitor to release the adapter..."
                    )
                }
                ObdState.adapterLock.lockInterruptibly()
                adapterLockHeld = true
                ui.post { scanProgressDialog?.setMessage("Connecting to OBD adapter...") }
                val adapter = getSystemService(BluetoothManager::class.java).adapter
                val e = Elm327(adapter.getRemoteDevice(address))
                e.connect()
                elm = e
                val report = ModuleScan.run(e) { progress ->
                    ui.post { updateScanProgress(progress) }
                }
                val dir = java.io.File(filesDir, "logs").apply { mkdirs() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                val file = java.io.File(dir, "scan-$stamp.txt")
                file.writeText(report.text)
                ui.post {
                    dismissScanProgress()
                    connectionText.text =
                        "Scan done: ${report.respondingAddresses} diagnostic address(es) replied"
                    shareFile(file, "text/plain")
                }
            } catch (ex: Exception) {
                ui.post {
                    dismissScanProgress()
                    connectionText.text = "Scan error: ${ex.message ?: "unknown error"}"
                }
            } finally {
                elm?.close()
                if (adapterLockHeld) ObdState.adapterLock.unlock()
                ObdState.scanning = false
                ObdState.update(newStatus = "Module scan finished; resuming live reads")
                ui.post { dismissScanProgress() }
            }
        }.start()
    }

    private fun showScanProgress() {
        scanProgressDialog?.dismiss()
        scanProgressDialog = ProgressDialog(this).apply {
            setTitle("Scanning vehicle modules")
            setMessage("Connecting to OBD adapter...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = ModuleScan.TOTAL_ADDRESSES
            progress = 0
            setProgressNumberFormat("%1d / %2d addresses")
            setCancelable(false)
            show()
        }
    }

    private fun updateScanProgress(progress: ScanProgress) {
        scanProgressDialog?.apply {
            setMessage("${progress.phase} · ${progress.respondingAddresses} address(es) replied")
            setProgress(progress.completed.coerceIn(0, progress.total))
        }
        connectionText.text =
            "Scanning ${progress.phase}: ${progress.completed}/${progress.total} addresses"
    }

    private fun dismissScanProgress() {
        scanProgressDialog?.dismiss()
        scanProgressDialog = null
    }

    private fun confirmCanCapture() {
        val address = Prefs.adapter(this)
        if (ObdState.scanning) {
            connectionText.text = "Another vehicle scan is already running"
            return
        }
        if (address == null || !hasPermissions()) {
            connectionText.text = "Choose your adapter before capturing CAN"
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Capture raw CAN traffic")
            .setMessage(
                "Listen-only for up to 10 seconds on 29-bit CAN. Park safely, switch the ignition " +
                    "on, and keep the engine off. Start the capture, wait a few seconds, then change " +
                    "one door or window state at a time, waiting about five seconds between changes. " +
                    "The live PID display pauses during capture and resumes afterward. " +
                    "No diagnostic data requests are sent. Body traffic may not be " +
                    "exposed, and raw frames may contain vehicle-identifying information."
            )
            .setPositiveButton("Start capture") { _, _ -> startCanCapture(address) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun startCanCapture(address: String) {
        if (ObdState.scanning) return
        ObdState.scanning = true
        ObdState.update(newStatus = "CAN capture active; live sensor polling paused")
        connectionText.text = "Preparing CAN capture..."
        showCanCaptureProgress(CAN_CAPTURE_DURATION_MS)
        Thread {
            try {
                val dir = java.io.File(filesDir, "logs").apply { mkdirs() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                val file = java.io.File(dir, "can-$stamp.txt")
                val started = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.US)
                    .format(java.util.Date())
                val time = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                val frameCounter = AtomicInteger()
                val frameCount = file.bufferedWriter().use { writer ->
                    writer.appendLine("OBD Alerts - passive CAN capture")
                    writer.appendLine("Capture started: $started")
                    writer.appendLine("Protocol: ISO 15765-4 CAN, 29-bit identifiers, 500 kbit/s")
                    writer.appendLine("Mode: ELM327 ATMA monitor; no diagnostic data requests sent")
                    writer.appendLine("Maximum listen time: 10 seconds")
                    writer.appendLine("Raw frames may contain vehicle-identifying information")
                    writer.appendLine()
                    val result = captureCanFrames(
                        address,
                        CAN_CAPTURE_DURATION_MS,
                        onFrame = { frame ->
                            val count = frameCounter.incrementAndGet()
                            writer.append(time.format(java.util.Date()))
                                .append(" | ")
                                .appendLine(frame)
                            if (count == 1 || count % 50 == 0) {
                                ui.post {
                                    updateCanCaptureProgress(
                                        scanProgressDialog?.progress ?: 0,
                                        count,
                                    )
                                }
                            }
                        },
                        onProgress = { elapsed ->
                            ui.post {
                                updateCanCaptureProgress(elapsed, frameCounter.get())
                            }
                        },
                        onStatus = { status ->
                            ui.post {
                                scanProgressDialog?.setMessage(status)
                                connectionText.text = status
                            }
                        },
                    )
                    writer.appendLine()
                    writer.appendLine("CAN frames captured: ${result.frameCount}")
                    result.frameCount
                }

                ui.post {
                    dismissScanProgress()
                    val resultMessage = if (frameCount == 0) {
                        "No frames in 10 seconds; adapter or vehicle gateway may hide CAN traffic"
                    } else {
                        "Capture finished: $frameCount CAN frames"
                    }
                    connectionText.text = resultMessage
                    Toast.makeText(this, resultMessage, Toast.LENGTH_LONG).show()
                    shareFile(file, "text/plain")
                }
            } catch (ex: Exception) {
                ui.post {
                    dismissScanProgress()
                    connectionText.text = "CAN capture error: ${ex.message ?: "unknown error"}"
                    Toast.makeText(
                        this,
                        "CAN capture failed: ${ex.message ?: "unknown error"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } finally {
                ObdState.scanning = false
                ObdState.update(newStatus = "CAN capture finished; resuming live reads")
                ui.post { dismissScanProgress() }
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun captureCanFrames(
        address: String,
        durationMillis: Long,
        onFrame: (String) -> Unit,
        onProgress: (Int) -> Unit,
        readStandardPids: Boolean = false,
        onPidSnapshot: (Map<Int, List<Int>>) -> Unit = {},
        onStatus: (String) -> Unit = {},
        monitorCan: Boolean = true,
        allowUnsupportedMonitor: Boolean = false,
        shouldStop: () -> Boolean = { false },
    ): CanCaptureResult {
        onStatus("Waiting for live PID polling to pause...")
        ObdState.adapterLock.lockInterruptibly()
        var elm: Elm327? = null
        try {
            val adapter = getSystemService(BluetoothManager::class.java).adapter
                ?: error("Bluetooth adapter is unavailable")
            val connection = Elm327(adapter.getRemoteDevice(address))
            elm = connection
            onStatus("Connecting to OBD adapter...")
            connection.connect()
            if (readStandardPids) {
                onStatus("Reading advertised standard PIDs (read-only)...")
                val pids = connection.readSupportedPids()
                val snapshot = linkedMapOf<Int, List<Int>>()
                pids.forEachIndexed { index, pid ->
                    onStatus("Reading standard PIDs ${index + 1}/${pids.size}...")
                    val exchange = connection.readPidExchange(pid) ?: return@forEachIndexed
                    snapshot[pid] = exchange.dataBytes
                }
                onPidSnapshot(snapshot)
            }
            if (!monitorCan) {
                onStatus("Adapter cannot passively monitor CAN; using standard PID readings only...")
                return CanCaptureResult(0, monitorUnavailable = true)
            }
            onStatus("Listening passively for CAN frames; received frame count will update live")
            return try {
                CanCaptureResult(
                    connection.monitorCan(durationMillis, onFrame, onProgress, shouldStop),
                )
            } catch (ex: CanMonitorUnsupportedException) {
                if (!allowUnsupportedMonitor) throw ex
                onStatus("Adapter cannot passively monitor CAN; using standard PID readings only...")
                CanCaptureResult(0, monitorUnavailable = true)
            }
        } finally {
            elm?.close()
            ObdState.adapterLock.unlock()
        }
    }

    private fun showCanCaptureProgress(
        durationMillis: Long,
        title: String = "Capturing CAN traffic",
        progressLabel: String = title,
    ) {
        captureProgressLabel = progressLabel
        scanProgressDialog?.dismiss()
        scanProgressDialog = ProgressDialog(this).apply {
            setTitle(title)
            setMessage("Connecting to OBD adapter...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = (durationMillis / 1_000L).toInt()
            progress = 0
            setProgressNumberFormat("%1d / %2d seconds")
            setCancelable(false)
            show()
        }
    }

    private fun updateCanCaptureProgress(elapsedSeconds: Int, frameCount: Int = 0) {
        scanProgressDialog?.apply {
            progress = elapsedSeconds.coerceIn(0, max)
        }
        updateCanCaptureFrameCount(frameCount)
    }

    private fun updateCanCaptureFrameCount(frameCount: Int) {
        scanProgressDialog?.setMessage(
            if (frameCount == 0) {
                "Listening · no CAN frames received yet"
            } else {
                "Listening · $frameCount CAN frames received"
            },
        )
        val total = scanProgressDialog?.max ?: 0
        val elapsedSeconds = scanProgressDialog?.progress ?: 0
        connectionText.text =
            "$captureProgressLabel: ${elapsedSeconds.coerceAtMost(total)}/$total sec · $frameCount frames"
    }

    private fun chooseDiscoveryTarget() {
        val address = Prefs.adapter(this)
        if (ObdState.scanning) {
            connectionText.text = "Another vehicle scan is already running"
            return
        }
        if (address == null || !hasPermissions()) {
            connectionText.text = "Choose your adapter before discovering signals"
            return
        }

        val targets = discoveryTargets()
        AlertDialog.Builder(this)
            .setTitle("Choose a component to test")
            .setItems(targets.map { it.component }.toTypedArray()) { _, index ->
                confirmDiscoverySafety(address, targets[index])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun discoveryTargets(): List<DiscoveryTarget> {
        val repeatedDoorCycle = listOf("Closed", "Open", "Closed", "Open", "Closed")
        val targets = mutableListOf(
            DiscoveryTarget(
                "Front right door",
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off. " +
                    "Open and close only this door.",
            ),
            DiscoveryTarget(
                "Front left door",
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off. " +
                    "Open and close only this door.",
            ),
            DiscoveryTarget(
                "Rear right door",
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off. " +
                    "Open and close only this door.",
            ),
            DiscoveryTarget(
                "Rear left door",
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off. " +
                    "Open and close only this door.",
            ),
            DiscoveryTarget(
                "Trunk",
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off. " +
                    "Open and close only the trunk.",
            ),
            DiscoveryTarget(
                "Hood",
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off, and " +
                    "allow hot components to cool. Do not reach near moving or hot parts.",
            ),
        )
        listOf(
            "Front right window",
            "Front left window",
            "Rear right window",
            "Rear left window",
            "Sunroof (if equipped)",
        ).forEach { component ->
            targets += DiscoveryTarget(
                component,
                repeatedDoorCycle,
                "Keep the vehicle parked and stationary, with ignition on and engine off. Move " +
                    "only this window between closed and a repeatable partly-open position; keep " +
                    "hands clear of moving glass.",
            )
        }
        targets += DiscoveryTarget(
            "Gear selector",
            listOf(
                "Park", "Reverse", "Neutral", "Drive",
                "Park", "Reverse", "Neutral", "Drive",
            ),
            "Only proceed if the vehicle can remain fully stationary: engage the parking brake, " +
                "hold the service brake, and follow the owner's manual. Do not shift while moving. " +
                "Cancel if any position cannot be selected safely.",
        )
        return targets
    }

    private fun confirmDiscoverySafety(address: String, target: DiscoveryTarget) {
        val gearWarning = if (target.component == "Gear selector") {
            "\n\nGear test: the app does not control the selector. Keep the vehicle stationary, " +
                "parking brake engaged, and service brake held throughout."
        } else {
            ""
        }
        AlertDialog.Builder(this)
            .setTitle("Guided signal discovery")
            .setMessage(
                "For each phase, the app reads the standard Mode 01 PIDs advertised by the " +
                    "vehicle, then listens to raw CAN traffic. Keep the requested state unchanged " +
                    "until the next prompt. " +
                    "Follow each prompt and change only ${target.component}. It compares repeated " +
                    "states and shows candidate PID bytes or CAN signals for review; it cannot " +
                    "guarantee they are verified Honda definitions.\n\n" +
                    target.safetyInstructions + gearWarning +
                    "\n\nPID requests are read-only; CAN monitoring is listen-only. Raw frames " +
                    "are saved locally and may contain vehicle-identifying information.",
            )
            .setPositiveButton("Begin") { _, _ ->
                discoverySession = DiscoverySession(address, target)
                promptDiscoveryPhase()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptDiscoveryPhase() {
        val session = discoverySession ?: return
        if (session.phases.size >= session.target.sequence.size) {
            finishSignalDiscovery(session)
            return
        }

        val phaseIndex = session.phases.size
        val state = session.target.sequence[phaseIndex]
        AlertDialog.Builder(this)
            .setTitle("Step ${phaseIndex + 1} of ${session.target.sequence.size}")
            .setMessage(
                "Set ${session.target.component} to $state. Keep other controls unchanged, " +
                    "wait for it to settle, then start the capture. Keep it in this state until " +
                    "the next prompt; advertised PID reads may take longer than the " +
                    "${CAN_DISCOVERY_PHASE_MS / 1_000L}-second CAN capture.",
            )
            .setPositiveButton("Record $state") { _, _ ->
                captureDiscoveryPhase(session, state)
            }
            .setNegativeButton(if (phaseIndex == 0) "Cancel" else "Stop") { _, _ ->
                discoverySession = null
                connectionText.text = "Signal discovery cancelled"
            }
            .show()
    }

    private fun captureDiscoveryPhase(session: DiscoverySession, state: String) {
        if (ObdState.scanning) return
        ObdState.scanning = true
        ObdState.update(newStatus = "Signal discovery active; live sensor polling paused")
        connectionText.text = "Preparing $state capture..."
        showCanCaptureProgress(
            CAN_DISCOVERY_PHASE_MS,
            title = "Guided signal discovery",
            progressLabel = "Discovering vehicle signals",
        )
        Thread {
            val frames = mutableListOf<String>()
            var standardPids: Map<Int, List<Int>> = emptyMap()
            try {
                val count = captureCanFrames(
                    session.address,
                    CAN_DISCOVERY_PHASE_MS,
                    onFrame = { frame ->
                        frames.add(frame)
                        if (frames.size == 1 || frames.size % 50 == 0) {
                            val frameCount = frames.size
                            ui.post { updateCanCaptureFrameCount(frameCount) }
                        }
                    },
                    onProgress = { elapsed ->
                        val frameCount = frames.size
                        ui.post { updateCanCaptureProgress(elapsed, frameCount) }
                    },
                    readStandardPids = true,
                    onPidSnapshot = { standardPids = it },
                    onStatus = { status ->
                        ui.post { scanProgressDialog?.setMessage(status) }
                    },
                    monitorCan = session.canMonitoringAvailable,
                    allowUnsupportedMonitor = true,
                )
                ui.post {
                    if (discoverySession !== session) return@post
                    if (count.frameCount == 0 && standardPids.isEmpty()) {
                        discoverySession = null
                        connectionText.text = "No vehicle data received; discovery stopped"
                        AlertDialog.Builder(this)
                            .setTitle("No vehicle data captured")
                            .setMessage(
                                "No standard PIDs responded and no CAN frames were captured. " +
                                    "Check the adapter connection and whether the vehicle exposes " +
                                    "data through the OBD connector.",
                            )
                            .setPositiveButton("Close", null)
                            .show()
                    } else {
                        if (count.monitorUnavailable) session.canMonitoringAvailable = false
                        session.phases += CanSignalPhase(
                            state = state,
                            frames = frames,
                            standardPids = standardPids,
                            canMonitoringAvailable = !count.monitorUnavailable,
                        )
                        connectionText.text =
                            "Recorded $state: ${count.frameCount} CAN frames, " +
                                "${standardPids.size} PIDs " +
                                "(${session.phases.size}/" +
                                "${session.target.sequence.size})"
                        promptDiscoveryPhase()
                    }
                }
            } catch (ex: Exception) {
                ui.post {
                    if (discoverySession === session) discoverySession = null
                    connectionText.text =
                        "Signal discovery error: ${ex.message ?: "unknown error"}"
                    AlertDialog.Builder(this)
                        .setTitle("Signal discovery failed")
                        .setMessage(ex.message ?: "Unknown capture error")
                        .setPositiveButton("Close", null)
                        .show()
                }
            } finally {
                ObdState.scanning = false
                ObdState.update(newStatus = "Signal discovery phase finished; resuming live reads")
                ui.post { dismissScanProgress() }
            }
        }.start()
    }

    private fun finishSignalDiscovery(session: DiscoverySession) {
        discoverySession = null
        val candidates = (
            CanSignalDiscovery.analyzeStandardPids(session.phases) +
                CanSignalDiscovery.analyze(session.phases)
            ).sortedWith(
                compareBy<CanSignalCandidate> { it.source }
                    .thenBy { it.identifier }
                    .thenBy { it.payloadByte },
            )
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val directory = java.io.File(filesDir, "logs").apply { mkdirs() }
        val reportFile = java.io.File(directory, "discovery-$stamp.txt")
        try {
            reportFile.writeText(
                CanSignalDiscovery.formatReport(
                    session.target.component,
                    session.phases,
                    candidates,
                ),
            )
        } catch (ex: Exception) {
            connectionText.text =
                "Could not save discovery report: ${ex.message ?: "unknown error"}"
            return
        }

        connectionText.text = "Discovery complete: ${candidates.size} candidate byte(s)"
        if (candidates.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No repeatable signal found")
                .setMessage(
                    "The captured states did not produce stable, repeatable standard PID or " +
                        "CAN-byte changes. This can happen when body traffic is not exposed at " +
                        "the OBD connector.",
                )
                .setNeutralButton("Share report") { _, _ ->
                    shareFile(reportFile, "text/plain")
                }
                .setPositiveButton("Close", null)
                .show()
            return
        }

        val selected = BooleanArray(candidates.size)
        AlertDialog.Builder(this)
            .setTitle("Review candidate signal")
            .setMessage(
                "These are repeated correlations, not verified Honda definitions. Select every " +
                    "candidate whose values match the prompted states. Leave unrelated changes " +
                    "unchecked.",
            )
            .setMultiChoiceItems(
                candidates.map { it.summary() }.toTypedArray(),
                selected,
            ) { _, index, checked -> selected[index] = checked }
            .setPositiveButton("Save selected") { _, _ ->
                val selectedCandidates = candidates.filterIndexed { index, _ -> selected[index] }
                if (selectedCandidates.isEmpty()) {
                    connectionText.text = "No signal mapping saved"
                } else {
                    try {
                        val mappingFile =
                            java.io.File(directory, SensorLogger.CAN_SIGNAL_MAPPINGS_FILE)
                        CanSignalDiscovery.appendMappings(
                            mappingFile,
                            session.target.component,
                            selectedCandidates,
                        )
                        connectionText.text =
                            "Saved ${selectedCandidates.size} signal mapping(s) for " +
                                session.target.component
                    } catch (ex: Exception) {
                        connectionText.text =
                            "Could not save mapping: ${ex.message ?: "unknown error"}"
                    }
                }
            }
            .setNeutralButton("Share report") { _, _ ->
                shareFile(reportFile, "text/plain")
            }
            .setNegativeButton("Not mapped", null)
            .show()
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
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermissions()) pickDevice() else connectionText.text = "Permission denied"
    }

    @SuppressLint("MissingPermission")
    private fun pickDevice() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices = adapter?.bondedDevices?.toList().orEmpty()
        if (devices.isEmpty()) {
            connectionText.text = "Pair the adapter in Android Bluetooth settings first"
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Select your OBD adapter")
            .setItems(devices.map { "${it.name} (${it.address})" }.toTypedArray()) { _, i ->
                Prefs.save(this, devices[i].address, true)
                ObdService.start(this)
                connectionText.text = "Connecting to ${devices[i].name}..."
            }
            .show()
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        setPadding(dp(15), dp(14), dp(15), dp(14))
        background = rounded(SURFACE, 16)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun weightedParams() = LinearLayout.LayoutParams(
        0,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        1f,
    )

    private fun marginParams(left: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply {
        if (left > 0) leftMargin = dp(left)
        if (bottom > 0) bottomMargin = dp(bottom)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private inner class MetricCard(
        context: android.content.Context,
        private val name: String,
        private val unit: String,
        private val max: Float,
    ) : LinearLayout(context) {
        private val valueText: TextView
        private val statusText: TextView
        private val track: View
        private var fraction = 0f
        private var latestRow: Row? = null

        init {
            orientation = VERTICAL
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = rounded(SURFACE, 14)
            setOnClickListener {
                val pid = latestRow?.pid ?: pidForMetric(name)
                if (pid != null) showSensorDetails(pid) else showRowDetails(latestRow)
            }
            addView(label(name.uppercase(), 10f, MUTED, true))
            valueText = label("--", 21f, Color.WHITE, true).apply {
                setPadding(0, dp(8), 0, dp(1))
            }
            addView(valueText)
            addView(label(unit, 11f, MUTED))
            statusText = label("No ECU reading yet", 9f, MUTED).apply {
                setPadding(0, dp(3), 0, 0)
            }
            addView(statusText)
            track = View(context).apply {
                background = rounded(SURFACE_LIGHT, 5)
                contentDescription = "$name level"
            }
            addView(track, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(5),
            ).apply { topMargin = dp(10) })
        }

        fun update(row: Row?) {
            latestRow = row
            valueText.text = row?.value?.removeSuffix(" $unit") ?: "--"
            statusText.text = if (row == null) "No ECU reading returned" else "LIVE ECU DATA"
            statusText.setTextColor(if (row == null) MUTED else GREEN)
            contentDescription = if (row == null) {
                "$name unavailable; no ECU reading returned"
            } else {
                "$name ${row.value}${if (row.warning) ", alert active" else ""}"
            }
            fraction = ((row?.numericValue() ?: 0f) / max).coerceIn(0f, 1f)
            valueText.setTextColor(if (row?.warning == true) AMBER else Color.WHITE)
            track.background = rounded(
                if (row?.warning == true) AMBER else if (row == null) SURFACE_LIGHT else ACCENT,
                5,
            )
            track.scaleX = fraction.coerceAtLeast(if (row == null) 1f else 0.08f)
            track.pivotX = 0f
        }
    }

    private inner class SpeedGauge(context: android.content.Context) : View(context) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SURFACE_LIGHT
            style = Paint.Style.STROKE
            strokeWidth = dp(11).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MUTED
            textAlign = Paint.Align.CENTER
            textSize = dp(12).toFloat()
        }
        private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ACCENT
            style = Paint.Style.STROKE
            strokeWidth = dp(11).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private var value = 0f
        private var hasValue = false
        private var unit = "km/h"
        private val bounds = RectF()

        fun update(newValue: Float?, newUnit: String) {
            hasValue = newValue != null
            value = (newValue ?: 0f).coerceIn(0f, 240f)
            unit = newUnit.ifBlank { "km/h" }
            contentDescription = if (hasValue) {
                "Vehicle speed $value $unit"
            } else {
                "Vehicle speed unavailable"
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val radius = min(width * 0.41f, height * 0.39f)
            val centerX = width / 2f
            val centerY = height * 0.55f
            bounds.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
            canvas.drawArc(bounds, 135f, 270f, false, trackPaint)
            if (hasValue) canvas.drawArc(bounds, 135f, 270f * value / 240f, false, activePaint)

            val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = MUTED
                strokeWidth = dp(2).toFloat()
            }
            for (index in 0..8) {
                val angle = Math.toRadians((135 + index * 33.75).toDouble())
                val inner = radius - dp(14)
                val outer = radius - dp(5)
                canvas.drawLine(
                    centerX + cos(angle).toFloat() * inner,
                    centerY + sin(angle).toFloat() * inner,
                    centerX + cos(angle).toFloat() * outer,
                    centerY + sin(angle).toFloat() * outer,
                    tickPaint,
                )
            }
            valuePaint.textSize = dp(32).toFloat()
            canvas.drawText(
                if (hasValue) value.toInt().toString() else "--",
                centerX,
                centerY + dp(36),
                valuePaint,
            )
            canvas.drawText(unit, centerX, centerY + dp(54), unitPaint)
        }
    }

    companion object {
        private val BG = Color.rgb(11, 18, 32)
        private val SURFACE = Color.rgb(22, 32, 49)
        private val SURFACE_LIGHT = Color.rgb(40, 54, 74)
        private val TEXT = Color.rgb(218, 228, 240)
        private val DIALOG_TEXT = Color.rgb(32, 42, 56)
        private val MUTED = Color.rgb(140, 157, 179)
        private val ACCENT = Color.rgb(42, 155, 232)
        private val GREEN = Color.rgb(57, 204, 139)
        private val AMBER = Color.rgb(255, 177, 66)
        private const val CAN_CAPTURE_DURATION_MS = 10_000L
        private const val CAN_DISCOVERY_PHASE_MS = 6_000L
    }
}
