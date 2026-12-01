package com.andrerinas.openheadunit.utils

import com.andrerinas.openheadunit.utils.WirelessStatus.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessPreflightTest {

    private fun inputs(
        sdk: Int = 32,
        route: Int = WirelessPreflight.ROUTE_WIFI_DIRECT,
        nativeMode: Boolean = true,
        wirelessAllowed: Boolean = true,
        bluetoothOn: Boolean = true,
        bluetoothConnect: Boolean = true,
        wifiOn: Boolean = true,
        fine: Boolean = true,
        locationOn: Boolean = true,
        nearby: Boolean = true,
        p2p: Boolean = true,
        hotspotSaved: Boolean = false,
    ) = WirelessPreflight.Inputs(
        sdk = sdk, nativeMode = nativeMode, wirelessAllowed = wirelessAllowed, route = route,
        bluetoothPresent = true, bluetoothOn = bluetoothOn, bluetoothConnectGranted = bluetoothConnect,
        wifiOn = wifiOn, fineLocationGranted = fine, locationOn = locationOn, nearbyWifiGranted = nearby,
        wifiDirectSupported = p2p, carHotspotNameSaved = hotspotSaved,
    )

    @Test
    fun `a ready Android 12 unit on Wi-Fi Direct has nothing to fix`() {
        assertTrue(WirelessPreflight.decide(inputs()).isEmpty())
    }

    @Test
    fun `Android 12 Wi-Fi Direct needs Location on and granted`() {
        assertEquals(
            listOf(Problem.LOCATION_PERMISSION, Problem.LOCATION_OFF),
            WirelessPreflight.decide(inputs(fine = false, locationOn = false)),
        )
    }

    @Test
    fun `Android 13 Wi-Fi Direct needs Nearby devices, not Location`() {
        assertEquals(
            listOf(Problem.NEARBY_PERMISSION),
            WirelessPreflight.decide(inputs(sdk = 33, nearby = false, fine = false, locationOn = false)),
        )
    }

    @Test
    fun `the car hotspot route only needs its name saved`() {
        assertEquals(
            listOf(Problem.CAR_HOTSPOT_NOT_SAVED),
            WirelessPreflight.decide(inputs(route = WirelessPreflight.ROUTE_CAR_HOTSPOT, wifiOn = false, locationOn = false)),
        )
        assertTrue(WirelessPreflight.decide(inputs(route = WirelessPreflight.ROUTE_CAR_HOTSPOT, hotspotSaved = true)).isEmpty())
    }

    @Test
    fun `Wi-Fi off and Bluetooth problems are reported`() {
        assertEquals(
            listOf(Problem.BLUETOOTH_OFF, Problem.BLUETOOTH_PERMISSION, Problem.WIFI_OFF),
            WirelessPreflight.decide(inputs(bluetoothOn = false, bluetoothConnect = false, wifiOn = false)),
        )
    }

    @Test
    fun `the app hotspot does not need the car's Wi-Fi on, but needs Location below Android 13`() {
        assertEquals(
            listOf(Problem.LOCATION_OFF),
            WirelessPreflight.decide(inputs(route = WirelessPreflight.ROUTE_APP_HOTSPOT, wifiOn = false, locationOn = false)),
        )
    }

    @Test
    fun `wireless left out of the connection types says only that`() {
        assertEquals(
            listOf(Problem.WIRELESS_OFF_IN_SETTINGS),
            WirelessPreflight.decide(inputs(wirelessAllowed = false, wifiOn = false)),
        )
    }

    @Test
    fun `nothing is checked outside native wireless mode`() {
        assertTrue(WirelessPreflight.decide(inputs(nativeMode = false, wifiOn = false)).isEmpty())
    }

    @Test
    fun `the status keeps route problems when the preflight is replaced`() {
        WirelessStatus.resetForTest()
        WirelessStatus.report(Problem.WIFI_DIRECT_OTHER_APP)
        WirelessStatus.replacePreflight(listOf(Problem.LOCATION_OFF))
        WirelessStatus.replacePreflight(emptyList())
        assertEquals(listOf(Problem.WIFI_DIRECT_OTHER_APP), WirelessStatus.state.value.problems)
        WirelessStatus.ok(WirelessStatus.Step.NETWORK_READY)
        assertTrue(WirelessStatus.state.value.problems.isEmpty())
    }
}
