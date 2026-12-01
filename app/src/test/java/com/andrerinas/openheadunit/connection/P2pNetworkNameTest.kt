package com.andrerinas.openheadunit.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pNetworkNameTest {

    private val shape = Regex("^DIRECT-[A-Z0-9]{2}-[A-Za-z0-9]+$")

    private fun assertValid(name: String) {
        assertTrue(name, shape.matches(name))
        assertTrue(name, name.toByteArray(Charsets.UTF_8).size <= 32)
    }

    @Test
    fun `an English device name is kept as it was`() {
        assertEquals("DIRECT-A7-BYDSeal06", P2pNetworkName.build("A7", "BYD Seal 06"))
        assertEquals("DIRECT-Q2-HeadUnit", P2pNetworkName.build("Q2", null))
    }

    @Test
    fun `an Arabic or Chinese device name falls back to an ASCII token`() {
        // isLetterOrDigit() kept these: 20 Arabic letters are 40 bytes, 20 CJK ones 60, and
        // setNetworkName() threw for either, which ended the 5 GHz request for the run.
        for (deviceName in listOf("سيارة بي واي دي سيل ستة الجديدة", "比亚迪海豹智能座舱车机系统名称很长很长", "")) {
            val name = P2pNetworkName.build("K3", deviceName)
            assertEquals(deviceName, "DIRECT-K3-${P2pNetworkName.FALLBACK_SUFFIX}", name)
            assertValid(name)
        }
    }

    @Test
    fun `only the ASCII letters and digits of a mixed name survive`() {
        val name = P2pNetworkName.build("Z9", "BYD سيل 06 海豹 é ①")
        assertEquals("DIRECT-Z9-BYD06", name)
        assertValid(name)
    }

    @Test
    fun `a long name is cut to twenty characters and stays within 32 bytes`() {
        val name = P2pNetworkName.build("00", "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
        assertEquals("DIRECT-00-ABCDEFGHIJKLMNOPQRST", name)
        assertValid(name)
    }

    @Test
    fun `punctuation and emoji are dropped`() {
        val name = P2pNetworkName.build("M1", "Car's-AA_unit 🚗 #1")
        assertEquals("DIRECT-M1-CarsAAunit1", name)
        assertValid(name)
    }

    @Test
    fun `every name build makes can be saved and offered again`() {
        for (deviceName in listOf("BYD Seal 06", null, "", "سيارة", "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")) {
            val name = P2pNetworkName.build("7Q", deviceName)
            assertTrue(name, P2pNetworkName.isReusable(name))
        }
    }

    @Test
    fun `a saved name of another shape is made again`() {
        assertFalse(P2pNetworkName.isReusable(null))
        assertFalse(P2pNetworkName.isReusable(""))
        assertFalse(P2pNetworkName.isReusable("DIRECT-A7"))
        assertFalse(P2pNetworkName.isReusable("Direct-A7-BYD"))
        assertFalse(P2pNetworkName.isReusable("DIRECT-A7-BYD Seal"))
        assertFalse(P2pNetworkName.isReusable("DIRECT-A7-سيارة"))
        assertFalse(P2pNetworkName.isReusable("DIRECT-A7-ABCDEFGHIJKLMNOPQRSTUVWXYZ"))
    }

    @Test
    fun `a saved network key is reused only if the builder would take it`() {
        assertTrue(P2pNetworkName.isReusableKey("Ab3dEf7hJk9m"))
        assertTrue(P2pNetworkName.isReusableKey("abcdefgh"))
        assertFalse(P2pNetworkName.isReusableKey(null))
        assertFalse(P2pNetworkName.isReusableKey("short7"))
        assertFalse(P2pNetworkName.isReusableKey("a".repeat(64)))
        assertFalse(P2pNetworkName.isReusableKey("has space1"))
        assertFalse(P2pNetworkName.isReusableKey("مفتاحمفتاح"))
    }
}
