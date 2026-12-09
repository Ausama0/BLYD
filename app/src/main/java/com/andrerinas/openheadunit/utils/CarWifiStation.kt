package com.andrerinas.openheadunit.utils

import android.content.Context
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager

/**
 * The car's own Wi-Fi connection (to a home network or a phone's hotspot), as far as an app may
 * read it, and what it does to the network BLYD makes for Android Auto.
 *
 * A head unit has one Wi-Fi radio. While its own Wi-Fi is joined to a network, a Wi-Fi Direct group
 * or a hotspot made on the same radio is put on that network's channel: on a Sealion 06 a 5 GHz
 * group was refused outright each time with the car joined on 2.4 GHz (2412 and 2417 MHz, reports
 * of 2026-12-04 and 2026-12-08), and Android Auto then shared a 2.4 GHz channel with the other
 * network. An app cannot disconnect the car (WifiManager.disconnect() does nothing for an app that
 * targets Android 10 or later), so all BLYD can do is say so where the driver looks.
 */
object CarWifiStation {

    /** The channel the car's own Wi-Fi is joined on, in MHz, or 0 when it is joined to no network. */
    @Suppress("DEPRECATION")
    fun mhz(context: Context): Int = try {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val info = wifi.connectionInfo
        // supplicantState, not the network's name or id: those are hidden from an app that is not
        // in front, and the state is not.
        if (info != null && info.supplicantState == SupplicantState.COMPLETED) info.frequency.coerceAtLeast(0) else 0
    } catch (e: Exception) {
        0
    }

    /** Pure. A channel in the 2.4 GHz band; 0 (not joined, or not known) is not one. */
    fun is24Ghz(mhz: Int): Boolean = mhz in 1..4000

    /**
     * Pure. Whether the car's own Wi-Fi on [stationMhz] is what keeps a network BLYD made on
     * [networkMhz] in the 2.4 GHz band. A network whose channel is not known (0) is taken to have
     * followed the car's own Wi-Fi, which is what this radio does.
     */
    fun holdsNetworkOn24Ghz(stationMhz: Int, networkMhz: Int): Boolean =
        is24Ghz(stationMhz) && networkMhz <= 4000
}
