package com.andrerinas.openheadunit.aap

/**
 * Which Wi-Fi lock a session holds on top of the one every session has always held.
 *
 * Every connection takes Android's "high performance" lock, as before. A wireless one adds the
 * low-latency lock (Android 10 and later), the mode Android has for real-time use. It is in force
 * only while the unit's own Wi-Fi is joined to a network, the screen is on and the app is in
 * front, and the high-performance lock takes over whenever one of those is not so.
 *
 * Joined to a network is exactly the case the first car was in (2026-12-08): one radio serving its
 * own Wi-Fi and BLYD's network on one 2.4 GHz channel, where every scan by the car's own Wi-Fi
 * takes the radio away from the phone. In this mode the system may scan less often. Whether this
 * unit's radio honours it is not known; it costs nothing where it does not.
 *
 * The cable is left exactly as it was: it gets no second lock.
 */
internal object WirelessWifiLockPolicy {

    /** WifiManager.WIFI_MODE_FULL_LOW_LATENCY exists from Android 10. */
    const val LOW_LATENCY_FROM_SDK = 29

    fun addsLowLatency(wirelessSession: Boolean, sdk: Int): Boolean =
        wirelessSession && sdk >= LOW_LATENCY_FROM_SDK
}
