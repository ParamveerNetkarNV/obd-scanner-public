package com.example.obdalerts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleSignalMappingsTest {

    @Test
    fun combinesReviewedMode01BitMappingsToResolveGearState() {
        val file = File.createTempFile("vehicle-signal-mappings", ".csv")
        val mappings = listOf(
            CanSignalCandidate(
                source = "Mode 01",
                identifier = "A4",
                payloadByte = 0,
                changedBits = 0x01,
                valuesByState = mapOf("Park" to 0, "Reverse" to 1, "Neutral" to 0, "Drive" to 1),
                phaseCount = 8,
                minimumSamplesPerPhase = 1,
            ),
            CanSignalCandidate(
                source = "Mode 01",
                identifier = "A4",
                payloadByte = 0,
                changedBits = 0x02,
                valuesByState = mapOf("Park" to 0, "Reverse" to 0, "Neutral" to 2, "Drive" to 2),
                phaseCount = 8,
                minimumSamplesPerPhase = 1,
            ),
        )

        try {
            CanSignalDiscovery.appendMappings(file, "Gear selector", mappings)
            val saved = VehicleSignalMappings.load(file)
            val reading = Row(
                name = "Unmapped standard PID A4",
                value = "03",
                warning = false,
                pid = 0xA4,
                exchange = ObdExchange(
                    pid = 0xA4,
                    request = "01A4",
                    rawResponse = "7E8 41 A4 03",
                    dataBytes = listOf(0x03),
                    capturedAtMillis = 1L,
                ),
            )

            assertEquals("Drive", VehicleSignalMappings.resolve("Gear selector", listOf(reading), saved))
            assertEquals(
                "Waiting for PID response",
                VehicleSignalMappings.resolve("Gear selector", emptyList(), saved),
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun canOnlyMappingIsNotPresentedAsLiveVehicleState() {
        val file = File.createTempFile("vehicle-can-mapping", ".csv")
        try {
            CanSignalDiscovery.appendMapping(
                file,
                "Front right door",
                CanSignalCandidate(
                    source = "CAN",
                    identifier = "18DAF110",
                    payloadByte = 2,
                    changedBits = 0x01,
                    valuesByState = mapOf("Closed" to 0, "Open" to 1),
                    phaseCount = 5,
                    minimumSamplesPerPhase = 3,
                ),
            )

            assertEquals(
                "CAN map saved · live CAN unavailable",
                VehicleSignalMappings.resolve(
                    "Front right door",
                    emptyList(),
                    VehicleSignalMappings.load(file),
                ),
            )
        } finally {
            file.delete()
        }
    }
}
