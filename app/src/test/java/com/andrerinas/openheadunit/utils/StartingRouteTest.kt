package com.andrerinas.openheadunit.utils

import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import com.andrerinas.openheadunit.aap.NativeTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/** A new install on DiLink 5.0 starts on the app hotspot; every other install is left as it is. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class StartingRouteTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)

    private val installedOn = 1_800_000_000_000L
    private val aDayLater = installedOn + 24L * 60 * 60 * 1000

    @Before fun aNewInstall() {
        prefs.edit().clear().commit()
        installed(first = installedOn, lastUpdate = installedOn)
    }

    /** What Android's package manager says about BLYD's own install. */
    private fun installed(first: Long, lastUpdate: Long) {
        val packages = shadowOf(context.packageManager)
        val known = packages.getInternalMutablePackageInfo(context.packageName)
        if (known != null) {
            known.firstInstallTime = first
            known.lastUpdateTime = lastUpdate
        } else {
            packages.installPackage(PackageInfo().apply {
                packageName = context.packageName
                firstInstallTime = first
                lastUpdateTime = lastUpdate
            })
        }
    }

    private fun storedRoute(): Int? = if (prefs.contains("native-ap-transport")) prefs.getInt("native-ap-transport", -1) else null

    // ---- The rule ----

    @Test fun `a new install on DiLink 5_0 with no route stored takes the app hotspot`() {
        assertEquals(StartingRoute.APP_HOTSPOT, StartingRoute.choose(routeStored = false, everUpdated = false, diLink50 = true))
        assertEquals(NativeTransport.LOCAL_HOTSPOT, NativeTransport.fromSetting(StartingRoute.APP_HOTSPOT))
    }

    @Test fun `every other case is left alone`() {
        for (routeStored in listOf(false, true)) for (everUpdated in listOf(false, true)) for (diLink50 in listOf(false, true)) {
            if (!routeStored && !everUpdated && diLink50) continue
            assertNull(
                "routeStored=$routeStored everUpdated=$everUpdated diLink50=$diLink50",
                StartingRoute.choose(routeStored, everUpdated, diLink50),
            )
        }
    }

    // ---- At the app's start ----

    @Test fun `the first start on DiLink 5_0 stores the app hotspot`() {
        val settings = Settings(context)
        assertFalse(settings.nativeApTransportStored)

        assertTrue(StartingRoute.applyAtStart(context, settings, diLink50 = true))

        assertEquals(2, storedRoute())
        assertEquals(2, Settings(context).nativeApTransport)
        assertTrue(Settings(context).nativeApTransportStored)
    }

    @Test fun `later starts change nothing, and a route picked afterwards stays`() {
        val settings = Settings(context)
        assertTrue(StartingRoute.applyAtStart(context, settings, diLink50 = true))
        assertFalse(StartingRoute.applyAtStart(context, settings, diLink50 = true))

        // The owner's car does have a hotspot: they pick it, and the next start leaves it.
        settings.nativeApTransport = 1
        assertFalse(StartingRoute.applyAtStart(context, Settings(context), diLink50 = true))
        assertEquals(1, storedRoute())
    }

    // A car whose hotspot works may be running on the default that was never stored.
    @Test fun `an install that was updated keeps the unstored default`() {
        installed(first = installedOn, lastUpdate = aDayLater)

        assertFalse(StartingRoute.applyAtStart(context, Settings(context), diLink50 = true))

        assertNull(storedRoute())
        assertEquals(1, Settings(context).nativeApTransport)
    }

    @Test fun `a route chosen before the first start is not replaced`() {
        for (chosen in listOf(0, 1, 2)) {
            prefs.edit().clear().commit()
            val settings = Settings(context).apply { nativeApTransport = chosen }
            assertFalse("route $chosen", StartingRoute.applyAtStart(context, settings, diLink50 = true))
            assertEquals(chosen, storedRoute())
        }
    }

    @Test fun `a new install on any other head unit keeps the car hotspot default`() {
        assertFalse(StartingRoute.applyAtStart(context, Settings(context), diLink50 = false))

        assertNull(storedRoute())
        assertEquals(1, Settings(context).nativeApTransport)
    }

    @Test fun `Android's two install times tell a new install from an updated one`() {
        assertFalse(StartingRoute.everUpdated(context))
        installed(first = installedOn, lastUpdate = aDayLater)
        assertTrue(StartingRoute.everUpdated(context))
    }

    // An install that cannot be told from an updated one is left alone.
    @Test fun `an install Android knows nothing about counts as updated`() {
        shadowOf(context.packageManager).removePackage(context.packageName)

        assertTrue(StartingRoute.everUpdated(context))
        assertFalse(StartingRoute.applyAtStart(context, Settings(context), diLink50 = true))
        assertNull(storedRoute())
    }
}
