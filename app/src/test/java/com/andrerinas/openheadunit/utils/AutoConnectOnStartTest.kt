package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoConnectOnStartTest {
    private fun decide(
        enabled: Boolean = true,
        alreadyDone: Boolean = false,
        nativeWireless: Boolean = true,
        wirelessAllowed: Boolean = true,
        sessionActive: Boolean = false,
        phone: String? = "AA:BB:CC:DD:EE:FF",
    ) = AutoConnectOnStart.shouldConnect(enabled, alreadyDone, nativeWireless, wirelessAllowed, sessionActive, phone)

    @Test fun `connects once on start with a known phone`() = assertTrue(decide())
    @Test fun `never twice in one app run`() = assertFalse(decide(alreadyDone = true))
    @Test fun `not when switched off`() = assertFalse(decide(enabled = false))
    @Test fun `not without a remembered phone`() { assertFalse(decide(phone = null)); assertFalse(decide(phone = " ")) }
    @Test fun `not while a session is already up`() = assertFalse(decide(sessionActive = true))
    @Test fun `not outside native wireless or with Wi-Fi left out`() {
        assertFalse(decide(nativeWireless = false))
        assertFalse(decide(wirelessAllowed = false))
    }
}
