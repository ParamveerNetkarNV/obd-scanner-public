package com.example.obdalerts

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @Test
    fun mainScreenShowsMonitorActionsAndEmptyState() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Choose OBD adapter (auto-connect)")).check(matches(isDisplayed()))
            onView(withText("Stop auto-connect")).check(matches(isDisplayed()))
            onView(withText("Scan car modules (read-only)")).check(matches(isDisplayed()))
            onView(withText("Nothing to show")).check(matches(isDisplayed()))
        }
    }
}
