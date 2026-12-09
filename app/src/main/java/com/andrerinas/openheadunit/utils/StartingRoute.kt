package com.andrerinas.openheadunit.utils

import android.content.Context
import com.andrerinas.openheadunit.hud.DiLink50

/**
 * The wireless route a new install starts on (BLYD 1.0.8).
 *
 * Every install used to start on the car hotspot route, DiAuto's default. On DiLink 5.0 that is the
 * one route known not to work: the Sealion 06 and the Seal 6 lock the car's hotspot switch, and the
 * app hotspot is the route that connects there. So on those units an install that has never been
 * updated, and has never stored a route, starts on the app hotspot.
 *
 * Nothing else moves:
 *  - an install that was updated keeps what it had, stored or not, because a car whose hotspot does
 *    work may be running on the unstored default;
 *  - other head units keep the car hotspot, which can run on 5 GHz there and carry the full picture;
 *  - a route the user picks is stored by the screen that picks it and is never replaced here.
 */
object StartingRoute {
    /** [Settings.nativeApTransport] for the app hotspot (NativeTransport.LOCAL_HOTSPOT). */
    const val APP_HOTSPOT = 2

    /** The route to store now, or null to leave this install as it is. */
    fun choose(routeStored: Boolean, everUpdated: Boolean, diLink50: Boolean): Int? =
        if (!routeStored && !everUpdated && diLink50) APP_HOTSPOT else null

    /**
     * Whether this install has been updated since it was first put on the unit: Android stamps both
     * times with the same value on a first install. True when it will not say, so that an install
     * which cannot be told from an updated one is left alone.
     */
    internal fun everUpdated(context: Context): Boolean = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime != info.firstInstallTime
    } catch (e: Exception) {
        true
    }

    /**
     * Run when the app starts, before anything reads the route. Stores a route at most once in an
     * install's life, and says whether it did.
     */
    fun applyAtStart(context: Context, settings: Settings, diLink50: Boolean = DiLink50.onThisUnit): Boolean {
        // Every other head unit: nothing to decide, and nothing asked of the system.
        if (!diLink50) return false
        val route = choose(settings.nativeApTransportStored, everUpdated(context), diLink50 = true) ?: return false
        settings.nativeApTransport = route
        AppLog.i("StartingRoute: a new install on DiLink 5.0 starts on the app hotspot route")
        return true
    }
}
