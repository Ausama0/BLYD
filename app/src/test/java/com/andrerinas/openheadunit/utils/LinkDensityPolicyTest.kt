package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkDensityPolicyTest {
    @Test
    fun `1080p capped to 720p keeps the dp width`() {
        val scale = LinkDensityPolicy.scale(1920, 1080, 1280, 720)
        assertEquals(160, LinkDensityPolicy.scaledDpi(240, scale))
        // 1920 px at 240 dpi and 1280 px at 160 dpi are both 1280 dp wide.
        assertEquals(1920 * 160 / 240, 1280 * 160 / LinkDensityPolicy.scaledDpi(240, scale))
    }

    @Test
    fun `no shrink leaves the density alone`() {
        assertEquals(240, LinkDensityPolicy.scaledDpi(240, LinkDensityPolicy.scale(1920, 1080, 1920, 1080)))
        assertEquals(240, LinkDensityPolicy.scaledDpi(240, 1f))
    }

    @Test
    fun `a growing or unknown size never raises the density`() {
        assertEquals(1f, LinkDensityPolicy.scale(1280, 720, 1920, 1080))
        assertEquals(1f, LinkDensityPolicy.scale(0, 0, 1280, 720))
    }

    @Test
    fun `the density never drops below the floor`() {
        assertEquals(LinkDensityPolicy.MIN_DPI, LinkDensityPolicy.scaledDpi(100, 0.5f))
    }
}
