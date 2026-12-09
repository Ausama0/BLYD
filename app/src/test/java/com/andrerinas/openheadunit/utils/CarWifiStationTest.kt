package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWifiStationTest {

    @Test fun `the first car's case is named`() {
        // 2026-12-08: the car joined on channel 1, the Wi-Fi Direct group put on channel 1.
        assertTrue(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = 2412, networkMhz = 2412))
        // And the app hotspot, whose channel Android 12 does not tell an app.
        assertTrue(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = 2417, networkMhz = 0))
    }

    @Test fun `a car that is joined to nothing holds nothing back`() {
        assertFalse(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = 0, networkMhz = 2437))
        assertFalse(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = -1, networkMhz = 0))
    }

    @Test fun `a network that reached 5 GHz needs no advice whatever the car is joined to`() {
        assertFalse(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = 2412, networkMhz = 5180))
        assertFalse(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = 5745, networkMhz = 5745))
    }

    @Test fun `a car joined on 5 GHz is not what keeps a network on 2_4`() {
        assertFalse(CarWifiStation.holdsNetworkOn24Ghz(stationMhz = 5180, networkMhz = 2412))
    }

    @Test fun `the bands are told apart at the usual place`() {
        assertTrue(CarWifiStation.is24Ghz(2412))
        assertTrue(CarWifiStation.is24Ghz(2484))
        assertFalse(CarWifiStation.is24Ghz(5180))
        assertFalse(CarWifiStation.is24Ghz(0))
    }
}
