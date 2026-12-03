package com.andrerinas.openheadunit.utils

import android.app.Application
import android.content.Context
import com.andrerinas.openheadunit.aap.protocol.proto.Control
import com.andrerinas.openheadunit.utils.SessionShapePolicy.Size
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

private typealias Res = Control.Service.MediaSinkService.VideoConfiguration.VideoCodecResolutionType

/**
 * The app hotspot on 2.4 GHz asks for at most 720p (LocalHotspotPolicy.capsVideo): service
 * discovery sets a link ceiling before it reads the resolution, on a 1920x1080 panel whose
 * automatic choice is 1080p.
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE, qualifiers = "w1920dp-h1080dp-land-mdpi")
class HeadUnitScreenConfigLinkCeilingTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val metrics get() = context.resources.displayMetrics
    private val cap = Settings.Resolution._1280x720

    private fun settings() = Settings(context).apply {
        resolutionId = 0 // Automatic
        fullscreenMode = Settings.FullscreenMode.IMMERSIVE
    }

    @Before fun newlyStartedApp() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        HeadUnitScreenConfig.resetForTest()
    }

    // The object outlives the test; no ceiling may leak into another class's tests.
    @After fun noCeilingLeftBehind() = HeadUnitScreenConfig.resetForTest()

    /** What ServiceDiscoveryResponse.makeProto() does before it reads the resolution. */
    private fun announce(ceiling: Settings.Resolution?, settings: Settings = settings()) {
        HeadUnitScreenConfig.setLinkCeiling(ceiling)
        HeadUnitScreenConfig.init(context, metrics, settings)
        HeadUnitScreenConfig.beginSession()
    }

    @Test fun aCeilingCapsTheAnnouncementAndTheTouchSizeWithIt() {
        announce(cap)

        assertEquals(Res._1280x720, HeadUnitScreenConfig.negotiatedResolutionType)
        assertEquals(1280, HeadUnitScreenConfig.getNegotiatedWidth())
        assertEquals(720, HeadUnitScreenConfig.getNegotiatedHeight())
        assertEquals(Size(1280, 720), HeadUnitScreenConfig.sessionShape()?.resolution)
    }

    @Test fun aCeilingLowersTheDensityWithThePictureSoTheLayoutStaysTheSame() {
        val chosen = settings().apply { dpiPixelDensity = 240 }
        announce(null, chosen)
        assertEquals(240, HeadUnitScreenConfig.getDensityDpi())

        HeadUnitScreenConfig.resetForTest()
        announce(cap, settings().apply { dpiPixelDensity = 240 })
        assertEquals(Res._1280x720, HeadUnitScreenConfig.negotiatedResolutionType)
        assertEquals(160, HeadUnitScreenConfig.getDensityDpi())
    }

    @Test fun withoutACeilingNothingChanges() {
        announce(null)

        assertEquals(Res._1920x1080, HeadUnitScreenConfig.negotiatedResolutionType)
    }

    @Test fun aLowerChoiceIsNeverRaised() {
        announce(cap, settings().apply { resolutionId = Settings.Resolution._800x480.id })

        assertEquals(Res._800x480, HeadUnitScreenConfig.negotiatedResolutionType)
    }

    // init() returns early when nothing about the screen changed, so the ceiling has to act by itself.
    @Test fun aCeilingAppliesWhenInitHasNothingToRecalculate() {
        val settings = settings()
        announce(null, settings)
        HeadUnitScreenConfig.unlockResolution()

        announce(cap, settings)

        assertEquals(Res._1280x720, HeadUnitScreenConfig.negotiatedResolutionType)
    }

    // CommManager.transportedQuited keeps the lock. A 720p lock from a hotspot session must not
    // follow the next USB session, nor a 1080p lock the next hotspot one.
    @Test fun aLockFromAnEarlierSessionIsChosenAgainWhenTheCeilingChanges() {
        val settings = settings()
        announce(null, settings)
        HeadUnitScreenConfig.endSession()

        announce(cap, settings)
        assertEquals(Res._1280x720, HeadUnitScreenConfig.negotiatedResolutionType)
        HeadUnitScreenConfig.endSession()

        announce(null, settings)
        assertEquals(Res._1920x1080, HeadUnitScreenConfig.negotiatedResolutionType)
    }

    @Test fun aRunningSessionKeepsWhatItAnnounced() {
        announce(null)

        HeadUnitScreenConfig.setLinkCeiling(cap)
        assertEquals(Res._1920x1080, HeadUnitScreenConfig.negotiatedResolutionType)

        // The next session is chosen under the ceiling.
        HeadUnitScreenConfig.unlockResolution()
        assertEquals(Res._1280x720, HeadUnitScreenConfig.negotiatedResolutionType)
    }

    @Test fun aPortraitWindowIsCappedTo720pPortrait() {
        announce(cap)
        HeadUnitScreenConfig.unlockResolution()

        HeadUnitScreenConfig.updateSurfaceDimensions(950, 1080)

        assertEquals(Res._720x1280, HeadUnitScreenConfig.negotiatedResolutionType)
    }
}
