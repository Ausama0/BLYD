package com.andrerinas.openheadunit.aap

/**
 * Whether the foreground service also declares the location type.
 *
 * Below Android 13, Wi-Fi Direct (createGroup, requestGroupInfo) and the app's own hotspot pass a
 * location check that needs fine location *in use*: an app off screen only has it through a
 * foreground service of type location. Without it, a DiLink 5.0 unit (Android 12) that starts this
 * service at boot, with BYD's launcher on screen, fails every group creation as an "internal error"
 * and wireless never comes up; DiLink 5.1 (Android 13) checks NEARBY_WIFI_DEVICES instead and never
 * needed this.
 *
 * Only Android 10-12 (the type exists from 10, and 13+ does not need it), and only with fine
 * location granted, so nothing changes where it cannot help. Android grants the capability when
 * startForeground runs while the app is visible, so opening the app once is enough for the rest of
 * the drive; a start from boot alone gets it only with "Allow all the time".
 */
object ForegroundLocationPolicy {
    fun includeLocation(sdk: Int, fineLocationGranted: Boolean): Boolean =
        sdk in 29..32 && fineLocationGranted
}
