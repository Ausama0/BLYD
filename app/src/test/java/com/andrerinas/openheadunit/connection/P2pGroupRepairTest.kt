package com.andrerinas.openheadunit.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pGroupRepairTest {

    @Test
    fun `repairs back off from three seconds and stop after five`() {
        val delays = (0 until P2pGroupRepair.MAX_ATTEMPTS).map { P2pGroupRepair.delayMs(it) }
        assertEquals(listOf(3_000L, 6_000L, 12_000L, 24_000L, 48_000L), delays)
        assertNull(P2pGroupRepair.delayMs(P2pGroupRepair.MAX_ATTEMPTS))
        assertNull(P2pGroupRepair.delayMs(-1))
    }

    @Test
    fun `a group killed within seconds keeps the count, a working one starts it again`() {
        // Resetting on every formation would let something that drops the group every few seconds
        // keep this app recreating it forever.
        assertFalse(P2pGroupRepair.groupWasStable(upForMs = 5_000L, hadClient = false))
        assertTrue(P2pGroupRepair.groupWasStable(upForMs = P2pGroupRepair.STABLE_AFTER_MS, hadClient = false))
        assertTrue(P2pGroupRepair.groupWasStable(upForMs = 2_000L, hadClient = true))
    }
}
