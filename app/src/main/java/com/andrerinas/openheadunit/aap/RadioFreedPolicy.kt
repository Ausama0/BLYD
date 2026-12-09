package com.andrerinas.openheadunit.aap

/**
 * When the Wi-Fi Direct group is made again because the unit's own Wi-Fi has left the network
 * that kept the group on 2.4 GHz.
 *
 * A head unit refuses a 5 GHz group while its own Wi-Fi is joined on 2.4 GHz (a Sealion 06 did,
 * every time, in the reports of 2026-12-04 and 2026-12-08), and the home screen tells the driver
 * so and opens the car's Wi-Fi settings. When the driver comes back having disconnected it, the
 * group that is up is still the 2.4 GHz one, and a group that is up is otherwise kept. It is
 * made again at once, while the driver is looking, only while nobody is using it:
 *  - the running route is native Wi-Fi Direct;
 *  - no session is connected or connecting;
 *  - no phone is part-way in (it answered over Bluetooth and has not connected yet): its
 *    connection would be cut for the sake of the next one;
 *  - the manager says a new group would ask for 5 GHz again.
 *
 * When this says no because a phone is on its way, the next re-arming of the route (after that
 * session, or on a Connect press) makes the group again instead: AapService.initWifiMode.
 *
 * Pure, so it is unit-tested.
 */
object RadioFreedPolicy {
    fun remakeGroup(
        nativeWifiDirect: Boolean,
        sessionBusy: Boolean,
        phoneOnItsWay: Boolean,
        wouldAskForFiveGhzAgain: Boolean,
    ): Boolean = nativeWifiDirect && !sessionBusy && !phoneOnItsWay && wouldAskForFiveGhzAgain
}
