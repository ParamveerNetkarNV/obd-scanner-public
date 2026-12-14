package com.example.obdalerts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensorLoggerTest {

    @Test
    fun warningTransitionsAreLoggedImmediatelyDespiteSnapshotThrottle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "sensor-logger-${System.nanoTime()}")
        val logger = SensorLogger(directory)

        try {
            logger.maybeLog(listOf(Row("Control module voltage", "10.2 V", true)), Long.MAX_VALUE)
            logger.maybeLog(listOf(Row("Control module voltage", "10.1 V", true)), Long.MAX_VALUE)

            val firstEvent = logger.recentWarnings()
            assertEquals(1, firstEvent.size)
            assertTrue(firstEvent.single().contains("Control module voltage | 10.2 V"))

            logger.maybeLog(listOf(Row("Control module voltage", "12.4 V", false)), Long.MAX_VALUE)
            logger.maybeLog(listOf(Row("Control module voltage", "10.1 V", true)), Long.MAX_VALUE)

            assertEquals(2, logger.recentWarnings().size)
        } finally {
            logger.close()
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }
}
