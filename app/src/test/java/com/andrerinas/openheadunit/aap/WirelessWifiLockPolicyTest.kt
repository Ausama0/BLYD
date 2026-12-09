package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessWifiLockPolicyTest {

    // The first car: Android 12 (API 32), every wireless route on a shared 2.4 GHz channel.
    @Test fun `a wireless session on the car's Android asks for the low-latency mode`() {
        assertTrue(WirelessWifiLockPolicy.addsLowLatency(wirelessSession = true, sdk = 32))
        assertTrue(WirelessWifiLockPolicy.addsLowLatency(wirelessSession = true, sdk = 29))
    }

    // "don't do anything with the cable method": a cable session holds what it always held.
    @Test fun `the cable never gets the second lock`() {
        assertFalse(WirelessWifiLockPolicy.addsLowLatency(wirelessSession = false, sdk = 32))
        assertFalse(WirelessWifiLockPolicy.addsLowLatency(wirelessSession = false, sdk = 36))
    }

    @Test fun `an Android without the mode is not asked for it`() {
        assertFalse(WirelessWifiLockPolicy.addsLowLatency(wirelessSession = true, sdk = 28))
        assertFalse(WirelessWifiLockPolicy.addsLowLatency(wirelessSession = true, sdk = 21))
    }
}
