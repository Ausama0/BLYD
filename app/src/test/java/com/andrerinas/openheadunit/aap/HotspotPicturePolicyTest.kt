package com.andrerinas.openheadunit.aap

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class HotspotPicturePolicyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun rates(
        appHotspotCap: Boolean = true, capped: Boolean = true, hevc: Boolean = false,
        boost: Boolean = true, fpsLimit: Int = 60, held: Boolean = false,
    ) = HotspotPicturePolicy.frameRates(appHotspotCap, capped, hevc, boost, fpsLimit, held)

    private fun link(frames: Int, late: Int) = LinkLateness.Stats(frames, late, 0, 400L, late * 150L, 2_000_000L)

    @Before fun freshInstall() {
        context.getSharedPreferences("hotspot_picture", Context.MODE_PRIVATE).edit().clear().commit()
        HotspotPicturePolicy.resetForTest()
        HotspotPicturePolicy.attach(context)
    }

    @After fun nothingLeftBehind() = HotspotPicturePolicy.resetForTest()

    // --- what is offered ---

    @Test fun `the app hotspot offers its picture at 60 and at 30 fps`() {
        assertEquals(listOf(60, 30), rates())
    }

    @Test fun `a fps limit of 30 gives the single offer of 1_0_6`() {
        assertEquals(listOf(30), rates(fpsLimit = 30))
    }

    @Test fun `the boost switch off gives the single offer of 1_0_6`() {
        assertEquals(listOf(30), rates(boost = false))
    }

    @Test fun `a held offer is the single 30 fps one`() {
        assertEquals(listOf(30), rates(held = true))
    }

    // Its 1080p H.265 lift is an explicit choice in Settings and keeps the one offer it had.
    @Test fun `the H_265 lift keeps its one offer`() {
        assertEquals(listOf(30), rates(hevc = true))
    }

    @Test fun `the proven cap of another route keeps its one offer`() {
        assertEquals(listOf(30), rates(appHotspotCap = false, capped = true))
    }

    @Test fun `an uncapped session has the one frame rate it always had`() {
        assertEquals(listOf(60), rates(appHotspotCap = false, capped = false))
        assertEquals(listOf(30), rates(appHotspotCap = false, capped = false, fpsLimit = 30))
    }

    // --- what is remembered ---

    @Test fun `nothing is held on a fresh install`() {
        assertNull(HotspotPicturePolicy.holdReason(now))
    }

    @Test fun `a hang-up after the double offer holds it back at once`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = null, refused = true, framesShown = 0, link = null, nowMs = now)
        assertNotNull(HotspotPicturePolicy.holdReason(now + 1_000))
        // A hang-up alone is forgotten after a day: the phone may have left for another reason.
        assertNull(HotspotPicturePolicy.holdReason(now + day))
    }

    @Test fun `30 fps working after the refusal keeps it for 30 days`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = null, refused = true, framesShown = 0, link = null, nowMs = now)
        HotspotPicturePolicy.sessionEnded(true, offeredFull = false, chosenFps = 30, refused = false, framesShown = 900, link = null, nowMs = now + 20_000)
        assertNotNull(HotspotPicturePolicy.holdReason(now + 29 * day))
        assertNull(HotspotPicturePolicy.holdReason(now + 31 * day))
    }

    @Test fun `30 fps showing nothing does not confirm the refusal`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = null, refused = true, framesShown = 0, link = null, nowMs = now)
        HotspotPicturePolicy.sessionEnded(true, offeredFull = false, chosenFps = null, refused = false, framesShown = 0, link = null, nowMs = now + 20_000)
        assertNull(HotspotPicturePolicy.holdReason(now + 2 * day))
    }

    @Test fun `a good session at 60 fps holds nothing back`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = 60, refused = false, framesShown = 20_000, link = link(20_000, 300), nowMs = now)
        assertNull(HotspotPicturePolicy.holdReason(now + 1_000))
        assertTrue(HotspotPicturePolicy.describe(now + 1_000), HotspotPicturePolicy.describe(now + 1_000).startsWith("60 fps offered; last session 60 fps"))
    }

    @Test fun `a session at 60 fps whose frames came late asks for 30 for a week`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = 60, refused = false, framesShown = 20_000, link = link(20_000, 6_000), nowMs = now)
        assertNotNull(HotspotPicturePolicy.holdReason(now + 6 * day))
        assertNull(HotspotPicturePolicy.holdReason(now + 7 * day))
    }

    // The phone picked 30 by itself: a late link then is not the 60 fps offer's doing.
    @Test fun `late frames at the phone's own 30 fps hold nothing back`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = 30, refused = false, framesShown = 20_000, link = link(20_000, 6_000), nowMs = now)
        assertNull(HotspotPicturePolicy.holdReason(now + 1_000))
    }

    @Test fun `a hotspot that shares the car's own 2_4 GHz channel is not offered 60 fps`() {
        assertEquals(
            HotspotPicturePolicy.SHARED_CHANNEL_REASON,
            HotspotPicturePolicy.holdReason(now, carWifiOn24Ghz = true))
        // Nothing is remembered: the next session, with the car off that network, is offered 60 again.
        assertNull(HotspotPicturePolicy.holdReason(now + 1_000, carWifiOn24Ghz = false))
        assertTrue(HotspotPicturePolicy.describe(now + 1_000), HotspotPicturePolicy.describe(now + 1_000).startsWith("60 fps offered"))
        // And it gives the single 30 fps offer of 1.0.6.
        assertEquals(listOf(30), HotspotPicturePolicy.frameRates(
            appHotspotCap = true, capped = true, hevc = false, boost = true, fpsLimit = 60, held = true))
    }

    @Test fun `other routes and the cable never write here`() {
        HotspotPicturePolicy.sessionEnded(false, offeredFull = true, chosenFps = null, refused = true, framesShown = 0, link = null, nowMs = now)
        assertNull(HotspotPicturePolicy.holdReason(now + 1_000))
    }

    @Test fun `turning the boost switch forgets what was learned`() {
        HotspotPicturePolicy.sessionEnded(true, offeredFull = true, chosenFps = null, refused = true, framesShown = 0, link = null, nowMs = now)
        HotspotPicturePolicy.forget()
        assertNull(HotspotPicturePolicy.holdReason(now + 1_000))
    }
}
