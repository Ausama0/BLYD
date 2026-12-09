package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioFreedPolicyTest {

    private fun remake(
        nativeWifiDirect: Boolean = true,
        sessionBusy: Boolean = false,
        phoneOnItsWay: Boolean = false,
        wouldAskForFiveGhzAgain: Boolean = true,
    ) = RadioFreedPolicy.remakeGroup(nativeWifiDirect, sessionBusy, phoneOnItsWay, wouldAskForFiveGhzAgain)

    @Test fun `an idle group is made again once the car's Wi-Fi has left its 2_4 GHz network`() {
        assertTrue(remake())
    }

    @Test fun `a session that is up or coming up is never cut for it`() {
        assertFalse(remake(sessionBusy = true))
        assertFalse(remake(phoneOnItsWay = true))
    }

    @Test fun `the other routes and a stopped route are left alone`() {
        assertFalse(remake(nativeWifiDirect = false))
    }

    @Test fun `nothing is remade when the new group would be asked for the same way`() {
        assertFalse(remake(wouldAskForFiveGhzAgain = false))
    }
}
