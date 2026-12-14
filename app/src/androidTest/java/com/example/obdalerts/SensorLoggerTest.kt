package com.example.obdalerts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensorLoggerTest {

    @Test
    fun todayFilesIncludesCurrentLogTypesButNotOlderReports() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "sensor-logger-${System.nanoTime()}")
        val logger = SensorLogger(directory)
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

        try {
            logger.todayFile().writeText("sensor data")
            logger.todayWarningsFile().writeText("warning event")
            File(directory, "scan-$today-120000.txt").writeText("module scan")
            File(directory, "can-$today-121000.txt").writeText("raw CAN capture")
            File(directory, "scan-20000101-120000.txt").writeText("old module scan")
            File(directory, "can-20000101-121000.txt").writeText("old CAN capture")

            assertEquals(
                listOf(
                    logger.todayFile().name,
                    logger.todayWarningsFile().name,
                    "scan-$today-120000.txt",
                    "can-$today-121000.txt",
                ),
                logger.todayFiles().map { it.name },
            )
        } finally {
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }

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
