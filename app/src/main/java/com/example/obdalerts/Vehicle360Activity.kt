package com.example.obdalerts

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.IOException

class Vehicle360Activity : Activity() {

    private lateinit var diagram: Vehicle360Diagram
    private lateinit var gearState: TextView
    private lateinit var mappingStatus: TextView
    private lateinit var componentRows: LinearLayout
    private val gearChips = mutableListOf<TextView>()
    private val ui = Handler(Looper.getMainLooper())
    private val stateViews = mutableMapOf<String, LinearLayout>()
    private val listener: () -> Unit = { ui.post { renderStates() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = Color.rgb(11, 18, 32)
        window.navigationBarColor = Color.rgb(11, 18, 32)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }

        content.addView(button("Back to dashboard") { finish() })
        content.addView(text("360° VEHICLE VIEW", 22f, Color.WHITE, true), margins(top = 18))
        content.addView(
            text(
                "Original vehicle schematic · not a Honda photograph or exact body rendering",
                12f,
                MUTED,
            ),
            margins(top = 4, bottom = 14),
        )

        val vehicleCard = panel().apply {
            orientation = LinearLayout.VERTICAL
            addView(text("BODY STATUS", 12f, MUTED, true))
            diagram = Vehicle360Diagram(this@Vehicle360Activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(330),
                ).apply { topMargin = dp(8) }
            }
            addView(diagram)
            componentRows = LinearLayout(this@Vehicle360Activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            addView(componentRows)
        }
        content.addView(vehicleCard, margins(bottom = 14))

        val gearCard = panel().apply {
            orientation = LinearLayout.VERTICAL
            addView(text("CVT SELECTOR · SCHEMATIC", 12f, MUTED, true))
            gearState = text("Unknown", 18f, Color.WHITE, true).apply {
                setPadding(0, dp(8), 0, dp(8))
            }
            addView(gearState)
            val positions = LinearLayout(this@Vehicle360Activity).apply {
                orientation = LinearLayout.HORIZONTAL
                listOf("Park", "Reverse", "Neutral", "Drive").forEach { state ->
                    val chip = selectorChip(state.first().toString())
                    gearChips += chip
                    addView(chip, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                        if (state != "Park") marginStart = dp(6)
                    })
                }
            }
            addView(positions)
            addView(
                text(
                    "This indicates selector state only when a reviewed live signal is available; " +
                        "it does not depict transmission internals.",
                    11f,
                    MUTED,
                ),
                margins(top = 9),
            )
        }
        content.addView(gearCard, margins(bottom = 14))

        mappingStatus = text("Loading saved signal mappings...", 12f, MUTED)
        content.addView(mappingStatus, margins(bottom = 8))
        content.addView(
            text(
                "States remain Unknown until a saved mapping matches live data. " +
                    "A saved CAN mapping is not live-monitored by this view yet.",
                11f,
                MUTED,
            ),
        )
        setContentView(scroll)
        renderStates()
    }

    override fun onStart() {
        super.onStart()
        ObdState.addListener(listener)
        renderStates()
    }

    override fun onStop() {
        ObdState.removeListener(listener)
        super.onStop()
    }

    private fun renderStates() {
        if (!::diagram.isInitialized) return
        val mappings = try {
            VehicleSignalMappings.load(File(filesDir, "logs/${SensorLogger.CAN_SIGNAL_MAPPINGS_FILE}"))
        } catch (ex: IOException) {
            mappingStatus.text = "Could not read signal mappings: ${ex.message ?: "I/O error"}"
            return
        } catch (ex: SecurityException) {
            mappingStatus.text = "Could not read signal mappings: ${ex.message ?: "unknown error"}"
            return
        }
        val states = COMPONENTS.associateWith { component ->
            VehicleSignalMappings.resolve(component, ObdState.rows, mappings)
        }
        diagram.setStates(states)
        gearState.text = states.getValue("Gear selector")
        listOf(
            "Front left door",
            "Front right door",
            "Rear left door",
            "Rear right door",
            "Front left window",
            "Front right window",
            "Rear left window",
            "Rear right window",
            "Hood",
            "Trunk",
            "Sunroof (if equipped)",
        ).forEach { component ->
            val state = states.getValue(component)
            val row = stateViews.getOrPut(component) {
                LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(5), dp(4), dp(5))
                    addView(
                        text(component, 12f, TEXT),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    addView(text(state, 12f, stateColor(state), true).also {
                        it.tag = component
                    })
                }
            }
            val stateLabel = (row.getChildAt(1) as TextView)
            stateLabel.text = state
            stateLabel.setTextColor(stateColor(state))
            if (row.parent == null) componentRows.addView(row)
        }
        val resolvedGear = states.getValue("Gear selector")
        for (index in 0 until 4) {
            val state = listOf("Park", "Reverse", "Neutral", "Drive")[index]
            val chip = gearChips.getOrNull(index) ?: continue
            chip.text = state.first().toString()
            chip.setTextColor(if (resolvedGear == state) Color.WHITE else MUTED)
            chip.background = rounded(if (resolvedGear == state) ACCENT else SURFACE_LIGHT)
        }
        val mode01Count = mappings.count { it.source == "Mode 01" }
        val canCount = mappings.count { it.source == "CAN" }
        mappingStatus.text =
            "$mode01Count standard PID mapping(s) · $canCount CAN mapping(s) saved"
    }

    private fun selectorChip(value: String): TextView =
        text(value, 16f, MUTED, true).apply {
            gravity = Gravity.CENTER
            background = rounded(SURFACE_LIGHT)
        }

    private fun stateColor(state: String): Int = when (state) {
        "Open" -> AMBER
        "Closed" -> GREEN
        "Park", "Reverse", "Neutral", "Drive" -> ACCENT
        else -> MUTED
    }

    private fun text(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
    ): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    private fun panel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = rounded(SURFACE)
    }

    private fun button(title: String, action: () -> Unit): Button =
        Button(this).apply {
            text = title
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(SURFACE_LIGHT)
            setOnClickListener { action() }
        }

    private fun margins(
        top: Int = 0,
        bottom: Int = 0,
    ): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun rounded(color: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(14).toFloat()
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private val BG = Color.rgb(11, 18, 32)
        private val SURFACE = Color.rgb(22, 32, 49)
        private val SURFACE_LIGHT = Color.rgb(40, 54, 74)
        private val TEXT = Color.rgb(218, 228, 240)
        private val MUTED = Color.rgb(140, 157, 179)
        private val ACCENT = Color.rgb(42, 155, 232)
        private val GREEN = Color.rgb(57, 204, 139)
        private val AMBER = Color.rgb(255, 177, 66)
        private val COMPONENTS = listOf(
            "Front left door",
            "Front right door",
            "Rear left door",
            "Rear right door",
            "Front left window",
            "Front right window",
            "Rear left window",
            "Rear right window",
            "Hood",
            "Trunk",
            "Sunroof (if equipped)",
            "Gear selector",
        )
    }
}

internal data class SavedVehicleSignal(
    val component: String,
    val source: String,
    val identifier: String,
    val payloadByte: Int,
    val bitMask: Int,
    val valuesByState: Map<String, Int>,
)

internal object VehicleSignalMappings {
    fun load(file: File): List<SavedVehicleSignal> {
        if (!file.isFile) return emptyList()
        return file.readLines().drop(1).mapNotNull(::parseRow)
    }

    fun resolve(
        component: String,
        rows: List<Row>,
        mappings: List<SavedVehicleSignal>,
    ): String {
        val componentMappings = mappings.filter { it.component == component }
        if (componentMappings.isEmpty()) return "Not mapped"
        val pidMappings = componentMappings.filter { it.source == "Mode 01" }
        if (pidMappings.isEmpty()) return "CAN map saved · live CAN unavailable"

        var possibleStates: Set<String>? = null
        pidMappings.forEach { mapping ->
            val pid = mapping.identifier.toIntOrNull(16) ?: return "Invalid PID mapping"
            val payload = rows.firstOrNull { it.pid == pid }?.exchange?.dataBytes
                ?: return "Waiting for PID response"
            val byteValue = payload.getOrNull(mapping.payloadByte)
                ?: return "Waiting for PID response"
            val value = byteValue and mapping.bitMask
            val stateMatches = mapping.valuesByState.filterValues { it == value }.keys
            if (stateMatches.isEmpty()) return "Unrecognized PID value"
            possibleStates = possibleStates?.intersect(stateMatches) ?: stateMatches
        }
        val resolved = possibleStates.orEmpty()
        return when (resolved.size) {
            1 -> resolved.first()
            0 -> "Conflicting mappings"
            else -> "Ambiguous"
        }
    }

    private fun parseRow(line: String): SavedVehicleSignal? {
        val fields = line.split(',').map { it.trim().removeSurrounding("\"") }
        if (fields.size < 7) return null
        val payloadByte = fields[3].toIntOrNull() ?: return null
        val mask = fields[4].split('|')
            .mapNotNull { it.toIntOrNull() }
            .fold(0) { result, bit ->
                if (bit in 0..7) result or (1 shl bit) else result
            }
        if (mask == 0) return null
        val valuesByState = fields[5].split(';').mapNotNull { value ->
            val separator = value.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            val state = value.substring(0, separator)
            val rawValue = value.substring(separator + 1).removePrefix("0x")
            rawValue.toIntOrNull(16)?.let { state to it }
        }.toMap()
        if (valuesByState.isEmpty()) return null
        return SavedVehicleSignal(
            component = fields[0],
            source = fields[1],
            identifier = fields[2],
            payloadByte = payloadByte,
            bitMask = mask,
            valuesByState = valuesByState,
        )
    }
}

private class Vehicle360Diagram(context: Context) : View(context) {
    private var states: Map<String, String> = emptyMap()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setStates(newStates: Map<String, String>) {
        if (states != newStates) {
            states = newStates
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val canvasWidth = width.toFloat()
        val centerX = canvasWidth / 2f
        fun d(value: Float) = value * density
        paint.style = Paint.Style.FILL
        paint.textSize = d(10f)
        paint.color = Color.rgb(140, 157, 179)
        canvas.drawText("FRONT", centerX - d(16f), d(15f), paint)
        drawPill(canvas, "Hood", "Hood", centerX, d(18f), d(82f), density)

        val body = RectF(centerX - d(48f), d(54f), centerX + d(48f), d(278f))
        paint.color = Color.rgb(68, 87, 111)
        canvas.drawRoundRect(body, d(34f), d(34f), paint)
        paint.color = Color.rgb(42, 155, 232)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d(2f)
        canvas.drawRoundRect(body, d(34f), d(34f), paint)
        paint.style = Paint.Style.FILL

        val cabin = RectF(centerX - d(38f), d(94f), centerX + d(38f), d(227f))
        paint.color = Color.rgb(26, 42, 62)
        canvas.drawRoundRect(cabin, d(18f), d(18f), paint)
        val windshield = Path().apply {
            moveTo(centerX - d(30f), d(101f))
            lineTo(centerX + d(30f), d(101f))
            lineTo(centerX + d(25f), d(136f))
            lineTo(centerX - d(25f), d(136f))
            close()
        }
        paint.color = Color.rgb(83, 128, 164)
        canvas.drawPath(windshield, paint)
        val rearGlass = Path().apply {
            moveTo(centerX - d(25f), d(187f))
            lineTo(centerX + d(25f), d(187f))
            lineTo(centerX + d(30f), d(220f))
            lineTo(centerX - d(30f), d(220f))
            close()
        }
        paint.color = Color.rgb(83, 128, 164)
        canvas.drawPath(rearGlass, paint)

        drawDoor(canvas, centerX - d(48f), d(139f), "Front left door", density, -1f)
        drawDoor(canvas, centerX + d(48f), d(139f), "Front right door", density, 1f)
        drawDoor(canvas, centerX - d(48f), d(190f), "Rear left door", density, -1f)
        drawDoor(canvas, centerX + d(48f), d(190f), "Rear right door", density, 1f)
        drawPill(canvas, "Front left", "Front left door", d(43f), d(116f), d(78f), density)
        drawPill(
            canvas,
            "Front right",
            "Front right door",
            canvasWidth - d(43f),
            d(116f),
            d(82f),
            density,
        )
        drawPill(canvas, "Rear left", "Rear left door", d(43f), d(218f), d(78f), density)
        drawPill(
            canvas,
            "Rear right",
            "Rear right door",
            canvasWidth - d(43f),
            d(218f),
            d(82f),
            density,
        )
        drawPill(canvas, "Trunk", "Trunk", centerX, d(282f), d(82f), density)
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(140, 157, 179)
        paint.textSize = d(9f)
        canvas.drawText("Side and roof window states are listed below", d(8f), d(320f), paint)
    }

    private fun drawDoor(
        canvas: Canvas,
        sideX: Float,
        y: Float,
        component: String,
        density: Float,
        direction: Float,
    ) {
        val state = states[component]
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * density
        paint.color = stateColor(state)
        if (state == "Open") {
            canvas.drawLine(sideX, y, sideX + direction * 13f * density, y + 9f * density, paint)
        } else {
            canvas.drawLine(sideX, y, sideX, y + 18f * density, paint)
        }
        paint.style = Paint.Style.FILL
    }

    private fun drawPill(
        canvas: Canvas,
        label: String,
        component: String,
        centerX: Float,
        centerY: Float,
        pillWidth: Float,
        density: Float,
    ) {
        val state = states[component] ?: "Not mapped"
        val x = centerX - pillWidth / 2f
        val y = centerY
        val rect = RectF(x, y, x + pillWidth, y + 32f * density)
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(22, 32, 49)
        canvas.drawRoundRect(rect, 9f * density, 9f * density, paint)
        paint.color = stateColor(state)
        paint.textSize = 9f * density
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(label, centerX, y + 12f * density, paint)
        paint.textSize = 8f * density
        canvas.drawText(displayState(state), centerX, y + 25f * density, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun displayState(state: String): String = when (state) {
        "Closed" -> "CLOSED"
        "Open" -> "OPEN"
        else -> "UNKNOWN"
    }

    private fun stateColor(state: String?): Int = when (state) {
        "Closed" -> Color.rgb(57, 204, 139)
        "Open" -> Color.rgb(255, 177, 66)
        else -> Color.rgb(140, 157, 179)
    }
}
