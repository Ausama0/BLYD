package com.andrerinas.openheadunit.hud

import com.andrerinas.openheadunit.hud.DashboardMap.Effect
import com.andrerinas.openheadunit.hud.DashboardMap.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardMapTest {
    // What the session that is up told the phone about the dashboard display.
    private val noSession: Boolean? = null
    private val withTheMap: Boolean? = true
    private val withoutTheMap: Boolean? = false

    @Test fun `off says off, whatever the session has`() {
        assertEquals(State.OFF, DashboardMap.state(enabled = false, announced = noSession))
        assertEquals(State.OFF, DashboardMap.state(enabled = false, announced = withTheMap))
        assertEquals(State.OFF, DashboardMap.state(enabled = false, announced = withoutTheMap))
    }

    @Test fun `on says on with no session and in a session that has the map`() {
        assertEquals(State.ON, DashboardMap.state(enabled = true, announced = noSession))
        assertEquals(State.ON, DashboardMap.state(enabled = true, announced = withTheMap))
    }

    // The phone is told about the dashboard once, when the connection starts.
    @Test fun `turned on in a session that began without the map it counts from the next connection`() {
        assertEquals(State.ON_FROM_NEXT_CONNECTION, DashboardMap.state(enabled = true, announced = withoutTheMap))
    }

    @Test fun `turning it off takes the map off the driver's display at once`() {
        assertEquals(Effect.HIDE_NOW, DashboardMap.effect(enabled = false, announced = withTheMap))
        // Nothing is showing in these two; closing a window that is not there does nothing.
        assertEquals(Effect.HIDE_NOW, DashboardMap.effect(enabled = false, announced = noSession))
        assertEquals(Effect.HIDE_NOW, DashboardMap.effect(enabled = false, announced = withoutTheMap))
    }

    @Test fun `turning it back on shows the map at once in a session that has the stream`() {
        assertEquals(Effect.SHOW_NOW, DashboardMap.effect(enabled = true, announced = withTheMap))
    }

    // A window opened for a session with no dashboard stream would stay black until it ends.
    @Test fun `turning it on opens nothing in a session that began without the map`() {
        assertEquals(Effect.NOTHING, DashboardMap.effect(enabled = true, announced = withoutTheMap))
    }

    // The connection's own start opens the map; a window with no session behind it never closes.
    @Test fun `turning it on opens nothing while no session is up`() {
        assertEquals(Effect.NOTHING, DashboardMap.effect(enabled = true, announced = noSession))
    }

    private fun report(
        announced: Boolean?, streamOpened: Boolean = false, askedToDraw: Boolean = false, pictures: Long = 0,
        window: String? = null,
    ) = DashboardMap.Session.describe(announced, streamOpened, askedToDraw, pictures, window)

    @Test fun `the report says when nothing has connected yet`() {
        assertEquals("no connection since BLYD was opened", report(announced = noSession))
    }

    @Test fun `the report says when the phone was never told about the dashboard`() {
        assertEquals(
            "the phone was not told about the dashboard (the switch was off when it connected)",
            report(announced = withoutTheMap),
        )
    }

    // What a working session looks like from the car: every link of the chain, in order.
    @Test fun `the report names every step of a session that had the map`() {
        assertEquals(
            "the phone was told about the dashboard; it opened the dashboard stream=yes; " +
                "BLYD asked it to draw there=yes; pictures received=5400; " +
                "window=OVERLAY on 3:shared_fission_bg_XDJAScreenProjection_0",
            report(announced = withTheMap, streamOpened = true, askedToDraw = true, pictures = 5400,
                window = "OVERLAY on 3:shared_fission_bg_XDJAScreenProjection_0"),
        )
    }

    // The cases that all look the same from the driver's seat (no map) and differ only here.
    @Test fun `the report tells a phone that sent nothing from a window that never opened`() {
        val phoneSentNothing = report(announced = withTheMap, streamOpened = true, askedToDraw = true,
            window = "OVERLAY on 3:shared_fission_bg_XDJAScreenProjection_0")
        assertTrue(phoneSentNothing, phoneSentNothing.contains("pictures received=0;"))

        val phoneNeverOpened = report(announced = withTheMap)
        assertTrue(phoneNeverOpened, phoneNeverOpened.contains("it opened the dashboard stream=no;"))
        assertTrue(phoneNeverOpened, phoneNeverOpened.endsWith("window=not opened"))

        val noDisplay = report(announced = withTheMap, streamOpened = true, askedToDraw = true, pictures = 900,
            window = "none: no dashboard display found")
        assertTrue(noDisplay, noDisplay.endsWith("pictures received=900; window=none: no dashboard display found"))
    }

    @Test fun `a new connection starts the report afresh`() {
        DashboardMap.Session.began(announced = true)
        DashboardMap.Session.channelAsked()
        DashboardMap.Session.routeReported()
        DashboardMap.Session.streamOpened()
        DashboardMap.Session.askedToDraw()
        repeat(3) { DashboardMap.Session.picture() }
        DashboardMap.Session.window("APP on 4:shared_fission_bg_XDJAScreenProjection_1")
        assertEquals(
            "the phone was told about the dashboard; it opened the dashboard stream=yes; " +
                "BLYD asked it to draw there=yes; pictures received=3; " +
                "window=APP on 4:shared_fission_bg_XDJAScreenProjection_1; " +
                "the phone asked for the dashboard channel=yes; the phone reported a route being navigated=yes",
            DashboardMap.Session.describe(),
        )
        DashboardMap.Session.began(announced = true)
        assertEquals(
            "the phone was told about the dashboard; it opened the dashboard stream=no; " +
                "BLYD asked it to draw there=no; pictures received=0; window=not opened; " +
                "the phone asked for the dashboard channel=no; the phone reported a route being navigated=no " +
                "(Android Auto draws this map only while a route is being navigated in Google Maps or Waze)",
            DashboardMap.Session.describe(),
        )
        DashboardMap.Session.began(announced = false)
        assertEquals(
            "the phone was not told about the dashboard (the switch was off when it connected)",
            DashboardMap.Session.describe(),
        )
    }

    // The first car, 2026-12-08: told about the dashboard three times, never a stream, and the
    // report could not say why. These two facts are what tell the causes apart.
    @Test fun `no stream reads differently with and without a route`() {
        val window = "APP on 3:shared_fission_bg_XDJAScreenProjection_0"
        val parked = DashboardMap.Session.describe(true, false, false, 0, window, channelAsked = false, routeReported = false)
        assertTrue(parked, parked.endsWith(
            "window=$window; the phone asked for the dashboard channel=no; " +
                "the phone reported a route being navigated=no (${DashboardMap.Session.NO_ROUTE_NOTE})"))

        // With a route and still no stream the note would be wrong, so it is not said.
        val navigating = DashboardMap.Session.describe(true, false, false, 0, window, channelAsked = false, routeReported = true)
        assertTrue(navigating, navigating.endsWith("the phone reported a route being navigated=yes"))

        // A stream that came needs no note either, route or not.
        val streaming = DashboardMap.Session.describe(true, true, true, 12, window, channelAsked = true, routeReported = false)
        assertTrue(streaming, streaming.endsWith("the phone reported a route being navigated=no"))
    }

    // The one thing about the dashboard only the driver can say, kept for the report.
    @Test fun `the test picture's line carries the window and the driver's answer`() {
        val where = "APP on 3:shared_fission_bg_XDJAScreenProjection_0 (1920x720)"
        assertEquals(
            "2026-12-10 18:22: shown as $where; the driver saw it=yes",
            DashboardMap.TestPicture.shown("2026-12-10 18:22", where, seen = true),
        )
        assertTrue(DashboardMap.TestPicture.shown("t", where, seen = false).endsWith("the driver saw it=no"))
        // Closed with the back key, by leaving the page, or left alone until it closed itself.
        assertTrue(DashboardMap.TestPicture.shown("t", where, seen = null).endsWith("the driver saw it=no answer"))
    }

    @Test fun `a test picture that could not be put up says why`() {
        assertEquals(
            "2026-12-10 18:22: not shown (every window was refused on 3:shared_fission_bg_XDJAScreenProjection_0 (1920x720))",
            DashboardMap.TestPicture.notShown(
                "2026-12-10 18:22", "every window was refused on 3:shared_fission_bg_XDJAScreenProjection_0 (1920x720)"),
        )
    }
}
