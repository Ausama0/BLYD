package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.utils.AppLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDirectVideoCapTest {
    @Test
    fun `a 2_4 GHz Wi-Fi Direct group caps the picture`() {
        // Seal 6, BLYD 1.0.5: group on 2417 MHz, 1080p60 asked, the phone hung up in 3 s.
        assertTrue(LocalHotspotPolicy.capsWifiDirect(wirelessSession = true, wifiDirectRoute = true, groupMhz = 2417))
    }

    @Test
    fun `an unknown band caps too`() {
        assertTrue(LocalHotspotPolicy.capsWifiDirect(true, true, groupMhz = 0))
    }

    @Test
    fun `a 5 GHz group keeps the full picture`() {
        assertFalse(LocalHotspotPolicy.capsWifiDirect(true, true, groupMhz = 5745))
    }

    @Test
    fun `other routes and USB are not touched`() {
        assertFalse(LocalHotspotPolicy.capsWifiDirect(wirelessSession = true, wifiDirectRoute = false, groupMhz = 2417))
        assertFalse(LocalHotspotPolicy.capsWifiDirect(wirelessSession = false, wifiDirectRoute = true, groupMhz = 2417))
    }

    @Test
    fun `the app hotspot keeps its own rule whatever else applies`() {
        val cap = LocalHotspotPolicy.capFor(hotspotCap = true, wifiDirectCap = false, fallbackCap = true)
        assertEquals(LocalHotspotPolicy.Cap.APP_HOTSPOT, cap)
    }

    @Test
    fun `Wi-Fi Direct on 2_4 GHz and a refused route get the proven picture`() {
        assertEquals(LocalHotspotPolicy.Cap.PROVEN, LocalHotspotPolicy.capFor(false, wifiDirectCap = true, fallbackCap = false))
        assertEquals(LocalHotspotPolicy.Cap.PROVEN, LocalHotspotPolicy.capFor(false, wifiDirectCap = false, fallbackCap = true))
        assertEquals(LocalHotspotPolicy.Cap.NONE, LocalHotspotPolicy.capFor(false, false, false))
    }

    @Test
    fun `the app hotspot and USB are never tracked for the fallback`() {
        assertNull(WirelessVideoFallback.routeKey(wireless = true, nativeTransport = NativeTransport.LOCAL_HOTSPOT, wifiDirectMhz = 0))
        assertNull(WirelessVideoFallback.routeKey(wireless = false, nativeTransport = NativeTransport.WIFI_DIRECT, wifiDirectMhz = 5745))
    }

    @Test
    fun `Wi-Fi Direct is tracked per band, and other routes by name`() {
        assertEquals("wifi_direct_5ghz", WirelessVideoFallback.routeKey(true, NativeTransport.WIFI_DIRECT, 5745))
        assertEquals("wifi_direct_2.4ghz", WirelessVideoFallback.routeKey(true, NativeTransport.WIFI_DIRECT, 2417))
        assertEquals("wifi_direct_2.4ghz", WirelessVideoFallback.routeKey(true, NativeTransport.WIFI_DIRECT, 0))
        assertEquals("car_hotspot", WirelessVideoFallback.routeKey(true, NativeTransport.HOTSPOT, 0))
        assertEquals("wireless", WirelessVideoFallback.routeKey(true, null, 0))
    }

    @Test
    fun `more than H264 720p at 30 fps counts as a bigger picture`() {
        assertFalse(SessionTrace.asksAboveProven(hevc = false, width = 1280, height = 720, fps = 30))
        assertFalse(SessionTrace.asksAboveProven(hevc = false, width = 800, height = 480, fps = 30))
        assertTrue("1080p", SessionTrace.asksAboveProven(false, 1920, 1080, 30))
        assertTrue("60 fps", SessionTrace.asksAboveProven(false, 1280, 720, 60))
        assertTrue("H.265", SessionTrace.asksAboveProven(true, 1280, 720, 30))
    }

    @Test
    fun `a quick hang-up on a big picture is a refusal`() {
        assertTrue(WirelessVideoFallback.isRefusal(
            wireless = true, askedAboveCap = true, reachedDiscovery = true, phoneEnded = true, seconds = 3, framesShown = 0,
        ))
    }

    @Test
    fun `anything else is not`() {
        fun refusal(
            wireless: Boolean = true, above: Boolean = true, discovery: Boolean = true,
            phone: Boolean = true, seconds: Long = 3, frames: Long = 0,
        ) = WirelessVideoFallback.isRefusal(wireless, above, discovery, phone, seconds, frames)
        assertFalse("USB", refusal(wireless = false))
        assertFalse("already 720p/30", refusal(above = false))
        assertFalse("before discovery", refusal(discovery = false))
        assertFalse("BLYD ended it", refusal(phone = false))
        assertFalse("a long session", refusal(seconds = WirelessVideoFallback.QUICK_DROP_SECONDS + 1))
        assertFalse("pictures were shown", refusal(frames = 12))
    }

    @Test
    fun `only the smaller picture showing after a refusal is kept`() {
        val enough = WirelessVideoFallback.CONFIRM_FRAMES
        assertTrue(WirelessVideoFallback.confirms(cappedByFallback = true, refusedEarlierThisRun = true, framesShown = enough))
        assertFalse("the band capped it, not a refusal", WirelessVideoFallback.confirms(false, true, enough))
        assertFalse("no refusal in this run", WirelessVideoFallback.confirms(true, false, enough))
        assertFalse("the smaller picture did not show either", WirelessVideoFallback.confirms(true, true, 0))
    }

    @Test
    fun `a kept refusal lasts 30 days`() {
        val day = 86_400_000L
        val keptAt = 1_800_000_000_000L
        assertTrue(WirelessVideoFallback.remembered(keptAt, keptAt + 29 * day))
        assertFalse(WirelessVideoFallback.remembered(keptAt, keptAt + 31 * day))
        assertFalse("nothing kept", WirelessVideoFallback.remembered(0L, keptAt))
        assertTrue("a clock set back keeps it", WirelessVideoFallback.remembered(keptAt, keptAt - day))
    }

    @Test
    fun `a refusal caps its own route for the run and no other`() {
        val logger = AppLog.LOGGER
        AppLog.LOGGER = object : AppLog.Logger {
            override fun println(priority: Int, tag: String, msg: String) = Unit
        }
        try {
            WirelessVideoFallback.resetForTest()
            WirelessVideoFallback.sessionEnded("wifi_direct_5ghz", refused = true, cappedByFallback = false, framesShown = 0)
            assertTrue(WirelessVideoFallback.isActive("wifi_direct_5ghz"))
            assertFalse(WirelessVideoFallback.isActive("car_hotspot"))
            assertFalse("the app hotspot has no key", WirelessVideoFallback.isActive(null))
            WirelessVideoFallback.resetForTest()
            assertFalse(WirelessVideoFallback.isActive("wifi_direct_5ghz"))
        } finally {
            AppLog.LOGGER = logger
        }
    }
}
