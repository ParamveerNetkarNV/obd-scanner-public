package com.example.obdalerts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanSignalDiscoveryTest {

    @Test
    fun findsOnlyBitsThatRepeatForClosedOpenClosedCycles() {
        val phases = listOf(
            phase("Closed", stateByte = 0x00),
            phase("Open", stateByte = 0x01),
            phase("Closed", stateByte = 0x00),
            phase("Open", stateByte = 0x01),
            phase("Closed", stateByte = 0x00),
        )

        val candidate = CanSignalDiscovery.analyze(phases).single()

        assertEquals("18DAF110", candidate.identifier)
        assertEquals(2, candidate.payloadByte)
        assertEquals(0x01, candidate.changedBits)
        assertEquals(mapOf("Closed" to 0x00, "Open" to 0x01), candidate.valuesByState)
        assertEquals(5, candidate.phaseCount)
        assertEquals(4, candidate.minimumSamplesPerPhase)
    }

    @Test
    fun groupsGearStateBitsAndRejectsInconsistentRepeatedStates() {
        val phases = listOf(
            phase("Park", stateByte = 0x00),
            phase("Reverse", stateByte = 0x01),
            phase("Neutral", stateByte = 0x02),
            phase("Drive", stateByte = 0x03),
            phase("Park", stateByte = 0x00),
            phase("Reverse", stateByte = 0x01),
            phase("Neutral", stateByte = 0x02),
            phase("Drive", stateByte = 0x03),
        )

        val candidate = CanSignalDiscovery.analyze(phases).single()

        assertEquals(0x03, candidate.changedBits)
        assertEquals(
            mapOf("Park" to 0, "Reverse" to 1, "Neutral" to 2, "Drive" to 3),
            candidate.valuesByState,
        )

        val inconsistent = phases.mapIndexed { index, captured ->
            if (index == 4) phase("Park", stateByte = 0x03) else captured
        }
        assertTrue(CanSignalDiscovery.analyze(inconsistent).isEmpty())
    }

    @Test
    fun detectsRepeatedChangesInAdvertisedMode01PidValues() {
        val phases = listOf(
            pidPhase("Park", 0x00),
            pidPhase("Drive", 0x01),
            pidPhase("Park", 0x00),
            pidPhase("Drive", 0x01),
        )

        val candidate = CanSignalDiscovery.analyzeStandardPids(phases).single()

        assertEquals("Mode 01", candidate.source)
        assertEquals("A4", candidate.identifier)
        assertEquals(1, candidate.payloadByte)
        assertEquals(0x01, candidate.changedBits)
        assertEquals(mapOf("Park" to 0, "Drive" to 1), candidate.valuesByState)
    }

    @Test
    fun parsesTimestampedFramesAndWritesFutureReadyMappingRows() {
        val phases = listOf(
            CanSignalPhase("Closed", List(3) { "12:00:00.001 | 7E8 8 00 00 00 00 00 00 00 00" }),
            CanSignalPhase("Open", List(3) { "12:00:01.001 | 7E8 8 00 00 01 00 00 00 00 00" }),
        )
        val candidate = CanSignalDiscovery.analyze(phases).single()
        val file = File.createTempFile("can-signal-mappings", ".csv")
        try {
            CanSignalDiscovery.appendMapping(file, "Front right door", candidate)

            val saved = file.readText()
            assertTrue(saved.contains("component,source,identifier,payload_byte,changed_bits"))
            assertTrue(saved.contains("\"Front right door\",\"CAN\",\"7E8\",\"2\",\"0\""))
            assertTrue(saved.contains("Closed=0x00;Open=0x01"))
        } finally {
            file.delete()
        }
    }

    private fun phase(state: String, stateByte: Int): CanSignalPhase =
        CanSignalPhase(
            state,
            (0..3).map { counter ->
                "18DAF110 8 00 %02X %02X 00 00 00 00 00".format(counter, stateByte)
            },
        )

    private fun pidPhase(state: String, value: Int): CanSignalPhase =
        CanSignalPhase(
            state = state,
            frames = emptyList(),
            standardPids = mapOf(0xA4 to listOf(0x12, value)),
        )
}
