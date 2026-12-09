package com.andrerinas.openheadunit.utils

import com.andrerinas.openheadunit.utils.WirelessStatus.Advice
import com.andrerinas.openheadunit.utils.WirelessStatus.Step
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class WirelessStatusAdviceTest {

    @Before fun fresh() = WirelessStatus.resetForTest()
    @After fun clean() = WirelessStatus.resetForTest()

    private val detail = "Wi-Fi Direct · 2.4 GHz (2412 MHz) · picture limited for this link"

    @Test fun `advice is set with the network it is about`() {
        WirelessStatus.setNetworkDetail(detail, Advice.CAR_WIFI_ON_24GHZ)
        assertEquals(detail, WirelessStatus.state.value.networkDetail)
        assertEquals(Advice.CAR_WIFI_ON_24GHZ, WirelessStatus.state.value.advice)
    }

    @Test fun `it stays while the session connects and is up`() {
        WirelessStatus.setNetworkDetail(detail, Advice.CAR_WIFI_ON_24GHZ)
        WirelessStatus.ok(Step.NETWORK_READY)
        WirelessStatus.connected()
        assertEquals(Advice.CAR_WIFI_ON_24GHZ, WirelessStatus.state.value.advice)
        WirelessStatus.resetSteps()
        assertEquals(Advice.CAR_WIFI_ON_24GHZ, WirelessStatus.state.value.advice)
    }

    @Test fun `it outlives the network until the car's own Wi-Fi is seen to change`() {
        WirelessStatus.setNetworkDetail(detail, Advice.CAR_WIFI_ON_24GHZ)
        // Ending Android Auto takes the network down as the driver comes back to the home screen.
        WirelessStatus.setNetworkDetail(null)
        assertNull(WirelessStatus.state.value.networkDetail)
        assertEquals(Advice.CAR_WIFI_ON_24GHZ, WirelessStatus.state.value.advice)
        WirelessStatus.clearAdvice()
        assertNull(WirelessStatus.state.value.advice)
    }

    @Test fun `no network gives no advice of its own`() {
        WirelessStatus.setNetworkDetail(null, Advice.CAR_WIFI_ON_24GHZ)
        assertNull(WirelessStatus.state.value.advice)
    }

    @Test fun `the next network says for itself whether it applies`() {
        WirelessStatus.setNetworkDetail(detail, Advice.CAR_WIFI_ON_24GHZ)
        // The driver disconnected the car's own Wi-Fi and the group came up on 5 GHz.
        WirelessStatus.setNetworkDetail("Wi-Fi Direct · 5 GHz (5180 MHz)")
        assertNull(WirelessStatus.state.value.advice)
        // The same words with the advice gone is a change too.
        WirelessStatus.setNetworkDetail(detail, Advice.CAR_WIFI_ON_24GHZ)
        WirelessStatus.setNetworkDetail(detail)
        assertNull(WirelessStatus.state.value.advice)
    }
}
