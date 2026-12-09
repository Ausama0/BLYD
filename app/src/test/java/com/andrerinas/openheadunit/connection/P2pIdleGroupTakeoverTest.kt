package com.andrerinas.openheadunit.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pIdleGroupTakeoverTest {
    @Test
    fun `a group this unit owns with nobody on it is taken over`() {
        // Seal 6, BLYD 1.0.5: such a group was up when BLYD first started and stopped the route
        // until the car's Wi-Fi was switched off and on.
        assertTrue(P2pIdleGroupTakeover.allowed(routeWanted = true, thisUnitOwnsGroup = true, clients = 0, takeoversInWindow = 0))
    }

    @Test
    fun `a group in use is left alone`() {
        assertFalse(P2pIdleGroupTakeover.allowed(true, true, clients = 1, takeoversInWindow = 0))
    }

    @Test
    fun `another device's group is left alone`() {
        assertFalse(P2pIdleGroupTakeover.allowed(true, thisUnitOwnsGroup = false, clients = 0, takeoversInWindow = 0))
    }

    @Test
    fun `nothing is taken over once the route is stopped`() {
        assertFalse(P2pIdleGroupTakeover.allowed(routeWanted = false, thisUnitOwnsGroup = true, clients = 0, takeoversInWindow = 0))
    }

    @Test
    fun `a group that keeps coming back ends the takeovers`() {
        assertTrue(P2pIdleGroupTakeover.allowed(true, true, 0, takeoversInWindow = P2pIdleGroupTakeover.MAX_PER_WINDOW - 1))
        assertFalse(P2pIdleGroupTakeover.allowed(true, true, 0, takeoversInWindow = P2pIdleGroupTakeover.MAX_PER_WINDOW))
    }

    @Test
    fun `with a CarPlay app installed only a Connect press takes an unused group`() {
        assertFalse(P2pIdleGroupTakeover.allowed(true, true, 0, 0, carPlayAppInstalled = true, userJustAsked = false))
        assertTrue(P2pIdleGroupTakeover.allowed(true, true, 0, 0, carPlayAppInstalled = true, userJustAsked = true))
        assertFalse("still never one in use", P2pIdleGroupTakeover.allowed(true, true, 1, 0, carPlayAppInstalled = true, userJustAsked = true))
    }

    @Test
    fun `a taken-over group counts as ours to remove, never as the current one`() {
        val ownership = P2pSessionOwnership()
        ownership.start()
        assertFalse(ownership.owns(true, "DIRECT-ab-Car"))
        ownership.adopt("DIRECT-ab-Car")
        assertTrue(ownership.owns(true, "DIRECT-ab-Car"))
        assertFalse(ownership.isCurrent("DIRECT-ab-Car"))
        assertTrue(ownership.wasTakenOver("DIRECT-ab-Car"))
    }

    @Test
    fun `a group of ours that reuses a taken-over name is ours to hand out`() {
        // The system-named request reuses the unit's one saved group name, whoever asked before.
        val ownership = P2pSessionOwnership()
        ownership.start()
        ownership.adopt("DIRECT-ab-Car")
        ownership.expectSystemName()
        assertTrue(ownership.created(ownership.generation))
        ownership.observeCreatedGroup(true, "DIRECT-ab-Car")
        assertTrue(ownership.isCurrent("DIRECT-ab-Car"))
        assertFalse(ownership.wasTakenOver("DIRECT-ab-Car"))
    }

    @Test
    fun `busy is waited out, a refusal is tried once more`() {
        val busy = NativeBandFailurePolicy.REASON_BUSY
        assertEquals(NativeBandFailurePolicy.BUSY_RETRY_DELAY_MS, NativeBandFailurePolicy.retryDelayMs(busy, retriesSoFar = 3, maxBusyRetries = 4))
        assertNull(NativeBandFailurePolicy.retryDelayMs(busy, retriesSoFar = 4, maxBusyRetries = 4))
        // Seal 6: ERROR (0) five times in a row, 4 to 216 ms each.
        assertEquals(NativeBandFailurePolicy.REFUSED_RETRY_DELAY_MS, NativeBandFailurePolicy.retryDelayMs(0, retriesSoFar = 0, maxBusyRetries = 4))
        assertNull(NativeBandFailurePolicy.retryDelayMs(0, retriesSoFar = 1, maxBusyRetries = 4))
        assertNull(NativeBandFailurePolicy.retryDelayMs(1, retriesSoFar = 1, maxBusyRetries = 4))
    }

    @Test
    fun `a refusal is remembered only for the channel the unit's own Wi-Fi was on`() {
        assertTrue(NativeBandFailurePolicy.remembers(0))
        assertFalse(NativeBandFailurePolicy.remembers(NativeBandFailurePolicy.REASON_BUSY))
        assertTrue(NativeBandFailurePolicy.stillRefused(refusedAtStationMhz = 2417, stationMhzNow = 2417))
        assertFalse("the car left that network", NativeBandFailurePolicy.stillRefused(2417, stationMhzNow = 0))
        assertFalse("the car moved to 5 GHz", NativeBandFailurePolicy.stillRefused(2417, stationMhzNow = 5180))
        assertFalse("never refused", NativeBandFailurePolicy.stillRefused(null, stationMhzNow = 2417))
    }

    @Test
    fun `a group that is up is worth making again only once the unit's own Wi-Fi has moved`() {
        // The first car, 2026-12-08: 5 GHz refused with the car joined on 2412 MHz.
        assertFalse("still on that network", NativeBandFailurePolicy.worthAskingAgain(2412, stationMhzNow = 2412))
        assertTrue("the driver disconnected it", NativeBandFailurePolicy.worthAskingAgain(2412, stationMhzNow = 0))
        assertTrue("the driver moved it to 5 GHz", NativeBandFailurePolicy.worthAskingAgain(2412, stationMhzNow = 5180))
        assertFalse("5 GHz was never refused", NativeBandFailurePolicy.worthAskingAgain(null, stationMhzNow = 0))
        // Refused again with the car's Wi-Fi off every network: nothing more to try until it joins one.
        assertFalse(NativeBandFailurePolicy.worthAskingAgain(0, stationMhzNow = 0))
        assertTrue("then it joined a 5 GHz network", NativeBandFailurePolicy.worthAskingAgain(0, stationMhzNow = 5180))
        // Another 2.4 GHz channel holds the radio just the same (2412 then 2417 MHz on that car).
        assertFalse(NativeBandFailurePolicy.worthAskingAgain(2412, stationMhzNow = 2417))
        assertFalse("back on 2.4 GHz after a refusal off every network", NativeBandFailurePolicy.worthAskingAgain(0, stationMhzNow = 2412))
    }
}
