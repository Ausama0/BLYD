package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the report's "Wireless setup" section says for a given value. The car this is for is not
 * the car available to test with, so these words are the only part of that section checked here.
 */
class WirelessSetupLabelsTest {

    /** A secret word in any of these lines would make the report filter drop it. */
    private val secret = Regex("(?i)\\b(password|passphrase|psk|token|private.?key|payload|hex)\\b")

    @Test fun plainAsciiIsTheVisibleAsciiRangeOnly() {
        assertTrue(WirelessSetupLabels.isPlainAscii("BYD Seal 6 ~!"))
        assertTrue(WirelessSetupLabels.isPlainAscii(""))
        assertFalse(WirelessSetupLabels.isPlainAscii("سيل ٦"))
        assertFalse(WirelessSetupLabels.isPlainAscii("Car\t1"))
        assertFalse(WirelessSetupLabels.isPlainAscii("Café"))
        // Arabic-Indic digits from a car keyboard look like digits and are not.
        assertFalse(WirelessSetupLabels.isPlainAscii("١٢٣٤٥٦٧٨"))
    }

    @Test fun keyLengthIsARangeNeverTheKey() {
        assertEquals("empty", WirelessSetupLabels.keyLengthBucket(""))
        assertEquals("<8", WirelessSetupLabels.keyLengthBucket("1234567"))
        assertEquals("8-63", WirelessSetupLabels.keyLengthBucket("12345678"))
        assertEquals("8-63", WirelessSetupLabels.keyLengthBucket("a".repeat(63)))
        assertEquals(">63", WirelessSetupLabels.keyLengthBucket("a".repeat(64)))
    }

    @Test fun aHotspotNameIsDescribedNotPrinted() {
        assertEquals("no", WirelessSetupLabels.hotspotName(""))
        assertEquals("yes, plain ASCII", WirelessSetupLabels.hotspotName("BYD-1234"))
        assertEquals(
            "yes, contains non-ASCII characters — some phones cannot match it",
            WirelessSetupLabels.hotspotName("سيارتي")
        )
        assertEquals("yes, plain ASCII, starts or ends with a space", WirelessSetupLabels.hotspotName("BYD-1234 "))
        assertEquals("yes, plain ASCII, longer than 32 bytes", WirelessSetupLabels.hotspotName("a".repeat(33)))
        assertFalse(WirelessSetupLabels.hotspotName("BYD-1234").contains("BYD"))
    }

    @Test fun aHotspotKeyIsDescribedNotPrinted() {
        assertEquals("no", WirelessSetupLabels.hotspotKey(""))
        assertEquals("yes, length 8-63, plain ASCII", WirelessSetupLabels.hotspotKey("secret123"))
        assertEquals("yes, length <8, plain ASCII", WirelessSetupLabels.hotspotKey("abc"))
        assertEquals("yes, length 8-63, contains non-ASCII characters", WirelessSetupLabels.hotspotKey("١٢٣٤٥٦٧٨"))
        assertFalse(WirelessSetupLabels.hotspotKey("secret123").contains("secret"))
    }

    @Test fun aStaticBssidOfZeroOrNothingIsAuto() {
        assertFalse(WirelessSetupLabels.staticBssidSet(null))
        assertFalse(WirelessSetupLabels.staticBssidSet(""))
        assertFalse(WirelessSetupLabels.staticBssidSet("0"))
        assertFalse(WirelessSetupLabels.staticBssidSet(" 0 "))
        assertTrue(WirelessSetupLabels.staticBssidSet("4e:b1:c7:94:48:3f"))
    }

    @Test fun connectionTypesSayWhenWirelessIsLeftOut() {
        assertEquals("none chosen (all allowed)", WirelessSetupLabels.connectionModes(emptySet()))
        assertEquals("usb, wifi", WirelessSetupLabels.connectionModes(setOf("wifi", "usb")))
        assertEquals("usb — WiFi not chosen, so wireless stays off", WirelessSetupLabels.connectionModes(setOf("usb")))
    }

    @Test fun modesAreNamed() {
        assertEquals("3 (native Android Auto)", WirelessSetupLabels.wirelessMode(3))
        assertEquals("9 (unknown)", WirelessSetupLabels.wirelessMode(9))
        assertEquals("0 (WiFi Direct)", WirelessSetupLabels.nativeTransport(0))
        assertEquals("1 (car hotspot)", WirelessSetupLabels.nativeTransport(1))
        assertEquals("allowed", WirelessSetupLabels.appOpMode(0))
        assertEquals("foreground", WirelessSetupLabels.appOpMode(4))
        assertEquals("other 7", WirelessSetupLabels.appOpMode(7))
        assertEquals("in_communication", WirelessSetupLabels.audioMode(3))
        assertEquals("other 4", WirelessSetupLabels.audioMode(4))
        assertEquals("foreground (100)", WirelessSetupLabels.importance(100))
        assertEquals("cached (400)", WirelessSetupLabels.importance(400))
        assertEquals("perceptible (130)", WirelessSetupLabels.importance(130))
        assertEquals("other (42)", WirelessSetupLabels.importance(42))
    }

    @Test fun bluetoothValuesAreNamed() {
        assertEquals("bonded", WirelessSetupLabels.bondState(12))
        assertEquals("other 9", WirelessSetupLabels.bondState(9))
        assertEquals("phone", WirelessSetupLabels.majorClass(0x0200))
        assertEquals("unknown", WirelessSetupLabels.majorClass(null))
        assertEquals("LE only", WirelessSetupLabels.deviceType(2))
        assertEquals("dual", WirelessSetupLabels.deviceType(3))
        assertEquals("unknown", WirelessSetupLabels.yesNo(null))
    }

    @Test fun noLabelHoldsAWordTheReportFilterDrops() {
        val lines = listOf(
            WirelessSetupLabels.hotspotName("سيارتي "),
            WirelessSetupLabels.hotspotKey("١٢٣٤٥٦٧٨"),
            WirelessSetupLabels.connectionModes(setOf("usb")),
            WirelessSetupLabels.majorClass(0x1234),
        )
        lines.forEach { assertFalse(it, secret.containsMatchIn(it)) }
    }
}
