package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledPhoneLinkAppsTest {
    @Test
    fun `the report names what is installed`() {
        assertEquals("none", InstalledPhoneLinkApps.describe(emptyList()))
        assertEquals("DiAuto", InstalledPhoneLinkApps.describe(listOf("DiAuto")))
        assertEquals("DiAuto, DiPlay", InstalledPhoneLinkApps.describe(listOf("DiAuto", "DiPlay")))
    }
}
