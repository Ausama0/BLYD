package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundLocationPolicyTest {
    @Test
    fun `Android 12 with location granted declares it`() {
        assertTrue(ForegroundLocationPolicy.includeLocation(32, true))
        assertTrue(ForegroundLocationPolicy.includeLocation(29, true))
    }

    @Test
    fun `Android 13 and later never declare it`() {
        assertFalse(ForegroundLocationPolicy.includeLocation(33, true))
        assertFalse(ForegroundLocationPolicy.includeLocation(36, true))
    }

    @Test
    fun `no grant or a too-old Android declares nothing`() {
        assertFalse(ForegroundLocationPolicy.includeLocation(32, false))
        assertFalse(ForegroundLocationPolicy.includeLocation(28, true))
    }
}
