package com.example.obdalerts

import android.graphics.Color
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.containsString
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals

@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @Before
    fun clearVehicleState() {
        ObdState.scanning = false
        ObdState.resetSensorSession()
        ObdState.update(
            newStatus = "Not connected",
            newRows = emptyList(),
            newSensorProgress = SensorProgress(0, 0),
        )
    }

    @After
    fun resetVehicleState() {
        ObdState.scanning = false
        ObdState.resetSensorSession()
        ObdState.update(
            newStatus = "Not connected",
            newRows = emptyList(),
            newSensorProgress = SensorProgress(0, 0),
        )
    }

    @Test
    fun dashboardShowsVehicleGraphicsActionsAndEmptyState() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Choose OBD adapter")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Stop auto-connect")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Scan modules")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Share today's logs")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Capture CAN")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Discover signals")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("360° Vehicle View")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Warning history")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("VEHICLE SPEED")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("CONTROL MODULE VOLTAGE")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("COOLANT TEMPERATURE")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withContentDescription("Coolant temperature unavailable; no ECU reading returned"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText("No live data yet")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withContentDescription("Engine RPM trend unavailable: no readings yet"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Pedal position trend unavailable: no readings yet"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun dashboardOpensSeparateVehicle360View() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("360° Vehicle View")).perform(scrollTo(), click())
            onView(withText("360° VEHICLE VIEW")).check(matches(isDisplayed()))
            onView(withText("BODY STATUS")).check(matches(isDisplayed()))
            onView(withText("CVT SELECTOR · SCHEMATIC")).check(matches(isDisplayed()))
        }
    }

    @Test
    fun warningHistoryUsesDarkTextOnLightDialog() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Warning history")).perform(scrollTo(), click())
            onView(withText("No warning events recorded yet.")).check { view, _ ->
                assertEquals(Color.rgb(32, 42, 56), (view as TextView).currentTextColor)
            }
        }
    }

    @Test
    fun dashboardVisualizesLiveEngineSpeedAndVoltage() {
        ObdState.update(
            newStatus = "Connected",
            newRows = listOf(
                Row("Engine RPM", "1250.0 rpm", false),
                Row("Coolant temperature", "91.0 °C", false),
                Row("Vehicle speed", "42.0 km/h", false),
                Row("Control module voltage", "13.8 V", false),
                Row("Pedal position sensor D", "50.2 %", false),
            ),
            newSensorProgress = SensorProgress(2, 4),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Reading PIDs 2/4 (50%) · 5 readings in last cycle"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText("ENGINE RUNNING")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withContentDescription("Control module voltage 13.8 V"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText("50.2")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withContentDescription("Pedal position 50.2 %"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Vehicle speed 42.0 km/h"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Voltage history chart, 1 sample"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Engine RPM trend, 1 sample, latest 1250 rpm"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Pedal position trend, 1 sample, latest 50 %"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Coolant temperature 91.0 °C"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun pedalPositionPidIsDecodedAsPercentage() {
        val row = Monitor.rows(
            supported = listOf(0x49),
            read = {
                ObdExchange(
                    pid = 0x49,
                    request = "0149",
                    rawResponse = "7E8 03 41 49 80",
                    dataBytes = listOf(128),
                    capturedAtMillis = 1L,
                )
            },
            dtcs = emptyList(),
        ).single()

        assertEquals("Pedal position sensor D", row.name)
        assertEquals("50.2 %", row.value)
        assertEquals(0x49, row.pid)
        assertEquals(listOf(128), row.exchange?.dataBytes)
    }

    @Test
    fun elmRepliesWithCanHeadersAreParsedIntoPidBytes() {
        val data = ObdResponseParser.dataAfter("7E8 04 41 0C 1A F8\r", "410C")
        val dtcData = ObdResponseParser.payloadsAfter("7E8 03 43 01 33\r", "43")

        assertEquals(listOf(0x1A, 0xF8), data?.toList())
        assertEquals(listOf(listOf(0x01, 0x33)), dtcData.map { it.toList() })
    }

    @Test
    fun everyMappedSensorHasItsDecoderFormula() {
        assertEquals(SensorCatalog.byPid.keys, SensorCatalog.decodeFormulaByPid.keys)
    }

    @Test
    fun tappingEngineTrendShowsReadableDetailsAndRawSessionHistory() {
        val exchange = ObdExchange(
            pid = 0x0C,
            request = "010C",
            rawResponse = "7E8 04 41 0C 13 88",
            dataBytes = listOf(0x13, 0x88),
            capturedAtMillis = 123L,
        )
        ObdState.update(
            newStatus = "Connected",
            newRows = listOf(Row("Engine RPM", "1250.0 rpm", false, 0x0C, exchange)),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withContentDescription("Engine RPM trend, 1 sample, latest 1250 rpm"))
                .perform(scrollTo(), click())
            onView(withText(containsString("LEVEL 1 · LIVE READING")))
                .check(matches(isDisplayed()))
            onView(withText("More details")).perform(click())
            onView(withText(containsString("Sensor reference: OBD-II PID 0x0C")))
                .check(matches(isDisplayed()))
            onView(withText(containsString("7E8 04 41 0C 13 88")))
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun tappingVoltageReadingShowsItsSensorReference() {
        val exchange = ObdExchange(
            pid = 0x42,
            request = "0142",
            rawResponse = "7E8 06 41 42 32 68",
            dataBytes = listOf(0x32, 0x68),
            capturedAtMillis = 123L,
        )
        ObdState.update(
            newStatus = "Connected",
            newRows = listOf(Row("Control module voltage", "12.9 V", false, 0x42, exchange)),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withContentDescription("Control module voltage 12.9 V"))
                .perform(scrollTo(), click())
            onView(withText("More details")).perform(click())
            onView(withText(containsString("Sensor reference: OBD-II PID 0x42")))
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun liveWarningPanelShowsReadableAlertText() {
        ObdState.update(
            newStatus = "Connected",
            newRows = listOf(
                Row("Coolant temperature", "110.0 °C", true),
                Row("Stored fault code", "P0133", true),
            ),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("2 active alerts · review below"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText(containsString("Coolant temperature: 110.0 °C")))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText(containsString("Stored fault code: P0133")))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun keyLiveSensorsArePolledEvenWhenNotInSupportedPidList() {
        val pids = Monitor.pidsToRead(listOf(0x0D))

        assertEquals(listOf(0x05, 0x0C, 0x0D, 0x49, 0x4A, 0x4B), pids)
        assertEquals(
            listOf(0x05, 0x0C, 0x49, 0x4A, 0x4B),
            Monitor.priorityPidsFor(pids),
        )
    }

    @Test
    fun liveDashboardKeepsLastReadingsVisibleDuringScan() {
        ObdState.scanning = true
        ObdState.update(
            newRows = listOf(Row("Engine RPM", "850.0 rpm", false, 0x0C)),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("SCAN ACTIVE · LIVE POLLING PAUSED"))
                .check(matches(isDisplayed()))
            onView(withText("Showing last readings · live updates resume when scan ends"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText("850.0 rpm")).perform(scrollTo()).check(matches(isDisplayed()))
        }
    }

    @Test
    fun sessionHistoryKeepsOnlyTheLatestSixtyExchangesPerPid() {
        repeat(61) { sample ->
            val exchange = ObdExchange(
                pid = 0x0C,
                request = "010C",
                rawResponse = "7E8 04 41 0C 00 00",
                dataBytes = listOf(0, sample),
                capturedAtMillis = sample.toLong(),
            )
            ObdState.update(
                newRows = listOf(Row("Engine RPM", "$sample rpm", false, 0x0C, exchange)),
            )
        }

        val history = ObdState.sensorHistory.getValue(0x0C)
        assertEquals(60, history.size)
        assertEquals(1L, history.first().capturedAtMillis)
        assertEquals(60L, history.last().capturedAtMillis)
    }

    @Test
    fun repeatedDashboardSnapshotsDoNotDuplicateSensorSamples() {
        val exchange = ObdExchange(
            pid = 0x0C,
            request = "010C",
            rawResponse = "7E8 04 41 0C 00 00",
            dataBytes = listOf(0, 0),
            capturedAtMillis = 123L,
        )
        val row = Row("Engine RPM", "0.0 rpm", false, 0x0C, exchange)

        ObdState.update(newRows = listOf(row))
        ObdState.update(newRows = listOf(row))

        assertEquals(1, ObdState.sensorHistory.getValue(0x0C).size)
    }

    @Test
    fun retainedRowsAreNotAddedToHistoryAsNewSensorSamples() {
        fun exchange(capturedAt: Long) = ObdExchange(
            pid = 0x0C,
            request = "010C",
            rawResponse = "7E8 04 41 0C 00 00",
            dataBytes = listOf(0, 0),
            capturedAtMillis = capturedAt,
        )
        val retained = Row("Engine RPM", "800.0 rpm", false, 0x0C, exchange(10L))
        val fresh = Row("Engine RPM", "850.0 rpm", false, 0x0C, exchange(20L))

        ObdState.update(newRows = listOf(retained))
        ObdState.resetSensorSession()
        ObdState.update(
            newRows = listOf(retained, fresh),
            newSensorSamples = listOf(fresh),
        )

        assertEquals(
            listOf(20L),
            ObdState.sensorHistory.getValue(0x0C).map { it.capturedAtMillis },
        )
    }
}
