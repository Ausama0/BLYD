package com.andrerinas.openheadunit.connection

/**
 * The frequency of the Wi-Fi Direct group BLYD hosts, for service discovery's video cap
 * ([com.andrerinas.openheadunit.aap.LocalHotspotPolicy.capsWifiDirect]). Written by
 * WifiDirectManager when it reads its own group, cleared when it stops. 0 means unknown.
 */
object WifiDirectLink {
    @Volatile var groupMhz: Int = 0
}
