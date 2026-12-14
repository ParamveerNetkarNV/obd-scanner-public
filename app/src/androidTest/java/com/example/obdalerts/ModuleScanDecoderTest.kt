package com.example.obdalerts

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModuleScanDecoderTest {

    @Test
    fun vinAndPartNumberAreDecodedAndRawRepliesAreRetained() {
        val vin = ModuleScanDecoder.formatRead(
            "Vehicle identification number",
            "22F190",
            "7E8 10 14 62 F1 90 31 48 47 43 4D 38 32\r\n" +
                "7E8 21 36 33 33 41 30 30 30 30 30 31",
        )
        val partNumber = ModuleScanDecoder.formatRead(
            "Module part number",
            "22F187",
            "7E8 62 F1 87 48 4F 4E 44 41 2D 45 43 55",
        )

        assertTrue(vin.contains("Vehicle identification number (VIN): 1HGCM82633A000001"))
        assertTrue(vin.contains("Raw ECU reply: 7E8 10 14 62 F1 90"))
        assertTrue(partNumber.contains("ECU part number: HONDA-ECU"))
        assertTrue(partNumber.contains("Raw ECU reply: 7E8 62 F1 87"))
    }

    @Test
    fun storedFaultsIncludeReadableStatusDescriptionsAndRawReply() {
        val report = ModuleScanDecoder.formatRead(
            "Stored diagnostic faults",
            "1902FF",
            "7E8 59 02 FF 01 33 00 0D",
        )

        assertTrue(report.contains("Fault code 0x013300"))
        assertTrue(report.contains("test was failing when queried"))
        assertTrue(report.contains("fault is pending confirmation"))
        assertTrue(report.contains("fault is confirmed/stored"))
        assertTrue(report.contains("Raw ECU reply: 7E8 59 02 FF"))
    }

    @Test
    fun unavailableDataIsExplainedAndTheAdapterReplyIsKept() {
        val report = ModuleScanDecoder.formatRead(
            "Vehicle identification number",
            "22F190",
            "NO DATA",
        )

        assertTrue(report.contains("The ECU did not provide this information"))
        assertTrue(report.contains("Raw ECU reply: NO DATA"))
    }

    @Test
    fun unsupportedRequestsIncludeTheEcuReasonCodeInPlainLanguage() {
        val report = ModuleScanDecoder.formatRead(
            "Stored diagnostic faults",
            "1902FF",
            "7E8 03 7F 19 11",
        )

        assertTrue(report.contains("The module declined service 0x19"))
        assertTrue(report.contains("this diagnostic service is not supported"))
        assertTrue(report.contains("Raw ECU reply: 7E8 03 7F 19 11"))
    }
}
