package com.andrerinas.openheadunit.utils

import android.app.Application
import android.content.Context
import com.andrerinas.openheadunit.aap.NativeTransport
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/** The app hotspot (2) used to be migrated to the car hotspot (1), which left that route unreachable. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class SettingsNativeApTransportTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before fun clean() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun theAppHotspotIsKeptAsChosen() {
        val settings = Settings(context)
        settings.nativeApTransport = 2
        assertEquals(2, settings.nativeApTransport)
        assertEquals(2, Settings(context).nativeApTransport)
        assertEquals(NativeTransport.LOCAL_HOTSPOT, NativeTransport.fromSetting(settings.nativeApTransport))
    }

    @Test fun aStoredTwoIsReadAsTheAppHotspot() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("native-ap-transport", 2).commit()
        assertEquals(2, Settings(context).nativeApTransport)
        assertEquals(2, context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).getInt("native-ap-transport", -1))
    }

    @Test fun theOtherRoutesAndTheDefaultAreUnchanged() {
        assertEquals(1, Settings(context).nativeApTransport)
        val settings = Settings(context)
        settings.nativeApTransport = 0
        assertEquals(0, settings.nativeApTransport)
        settings.nativeApTransport = 1
        assertEquals(1, settings.nativeApTransport)
    }
}
