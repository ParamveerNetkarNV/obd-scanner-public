package com.example.obdalerts

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals

@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @Before
    fun clearVehicleState() {
        ObdState.update(newStatus = "Not connected", newRows = emptyList())
    }

    @After
    fun resetVehicleState() {
        ObdState.update(newStatus = "Not connected", newRows = emptyList())
    }

    @Test
    fun dashboardShowsVehicleGraphicsActionsAndEmptyState() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Choose OBD adapter")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Stop auto-connect")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Scan modules")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Warning history")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("VEHICLE SPEED")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("CONTROL MODULE VOLTAGE")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("No live data yet")).perform(scrollTo()).check(matches(isDisplayed()))
        }
    }

    @Test
    fun dashboardVisualizesLiveEngineSpeedAndVoltage() {
        ObdState.update(
            newStatus = "Connected",
            newRows = listOf(
                Row("Engine RPM", "1250.0 rpm", false),
                Row("Vehicle speed", "42.0 km/h", false),
                Row("Control module voltage", "13.8 V", false),
                Row("Accelerator pedal position D", "50.2 %", false),
            ),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("ENGINE RUNNING")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withContentDescription("Control module voltage 13.8 V"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withText("50.2")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withContentDescription("Vehicle speed 42.0 km/h"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withContentDescription("Voltage history chart, 1 sample"))
                .perform(scrollTo())
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun acceleratorPedalPidIsDecodedAsPercentage() {
        val row = Monitor.rows(
            supported = listOf(0x49),
            read = { intArrayOf(128) },
            dtcs = emptyList(),
        ).single()

        assertEquals("Accelerator pedal position D", row.name)
        assertEquals("50.2 %", row.value)
    }
}
