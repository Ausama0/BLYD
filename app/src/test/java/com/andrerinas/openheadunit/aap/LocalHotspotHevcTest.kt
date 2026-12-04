package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHotspotHevcTest {
    @Test
    fun `automatic codec stays on 720p H264 even on a reliable decoder`() {
        // 1.0.4 picked H.265 here, and every app hotspot session on a Seal 6 then ended in seconds.
        val hevc = LocalHotspotPolicy.usesHevc(caps = true, codecSetting = "Auto", hevcReliable = true, hevcSupported = true)
        assertFalse(hevc)
        assertEquals(Settings.Resolution._1280x720, LocalHotspotPolicy.ceiling(true, hevc))
    }

    @Test
    fun `an explicit H265 choice gets 1080p`() {
        val hevc = LocalHotspotPolicy.usesHevc(caps = true, codecSetting = "H.265", hevcReliable = true, hevcSupported = true)
        assertTrue(hevc)
        assertEquals(Settings.Resolution._1920x1080, LocalHotspotPolicy.ceiling(true, hevc))
    }

    @Test
    fun `automatic codec without a reliable decoder keeps 720p H264`() {
        val hevc = LocalHotspotPolicy.usesHevc(caps = true, codecSetting = "Auto", hevcReliable = false, hevcSupported = true)
        assertFalse(hevc)
        assertEquals(Settings.Resolution._1280x720, LocalHotspotPolicy.ceiling(true, hevc))
    }

    @Test
    fun `an explicit codec choice is respected`() {
        assertTrue(LocalHotspotPolicy.usesHevc(true, "H.265", hevcReliable = false, hevcSupported = true))
        assertFalse(LocalHotspotPolicy.usesHevc(true, "H.265", hevcReliable = false, hevcSupported = false))
        assertFalse(LocalHotspotPolicy.usesHevc(true, "H.264", hevcReliable = true, hevcSupported = true))
    }

    @Test
    fun `an uncapped session is never touched`() {
        assertFalse(LocalHotspotPolicy.usesHevc(false, "Auto", hevcReliable = true, hevcSupported = true))
        assertNull(LocalHotspotPolicy.ceiling(false, false))
    }
}
