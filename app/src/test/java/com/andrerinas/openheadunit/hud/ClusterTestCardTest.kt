package com.andrerinas.openheadunit.hud

import org.junit.Assert.assertEquals
import org.junit.Test

class ClusterTestCardTest {

    private fun profile(
        size: ClusterMapConfig.Size = ClusterMapConfig.Size.NORMAL,
        markerX: Int = 0, markerY: Int = 0,
        width: ClusterMapConfig.Width = ClusterMapConfig.Width.COMPACT,
        window: ClusterMapConfig.Window? = null,
    ) = ClusterMapConfig.profile(size, ClusterMapConfig.Detail.NORMAL, markerX, markerY, width, window)

    private fun assertBox(expected: ClusterTestCard.Box, actual: ClusterTestCard.Box) {
        assertEquals(expected.left, actual.left, 0.002f)
        assertEquals(expected.top, actual.top, 0.002f)
        assertEquals(expected.right, actual.right, 0.002f)
        assertEquals(expected.bottom, actual.bottom, 0.002f)
    }

    // The first car announced "content=1920x720 ... insets=Insets(top=115, bottom=180, left=672,
    // right=691)": the name is framed where its phone would keep the car, x 35-64 %, y 16-75 %.
    @Test fun `across a whole layer the name sits in the safe area the phone was told`() {
        val p = profile()
        assertEquals(ClusterMapConfig.Insets(top = 115, bottom = 180, left = 672, right = 691), p.contentInsets)
        assertBox(ClusterTestCard.Box(0.35f, 0.16f, 0.64f, 0.75f), ClusterTestCard.block(p, sideWindow = false))
    }

    // The larger map is a smaller stream drawn bigger: the same share of the panel.
    @Test fun `the map size does not move it`() {
        assertBox(
            ClusterTestCard.block(profile(), sideWindow = false),
            ClusterTestCard.block(profile(size = ClusterMapConfig.Size.LARGE), sideWindow = false),
        )
    }

    @Test fun `it follows the marker and the width the driver chose`() {
        val moved = ClusterTestCard.block(profile(markerX = 1, markerY = -1), sideWindow = false)
        assertBox(ClusterTestCard.Box(0.45f, 0.06f, 0.74f, 0.65f), moved)
        val wide = ClusterTestCard.block(profile(width = ClusterMapConfig.Width.FULL), sideWindow = false)
        assertBox(ClusterTestCard.Box(0.03f, 0.16f, 0.97f, 0.75f), wide)
    }

    // Measured DiLink 5.1, Scenario and Simple: the card is only as large as the map's window.
    @Test fun `in a side window it is the middle of the window`() {
        val side = ClusterMapConfig.window(ClusterMapConfig.Theme.SCENARIO)
        assertEquals(ClusterTestCard.MIDDLE, ClusterTestCard.block(profile(window = side), sideWindow = true))
    }

    @Test fun `a safe area with no room to write in falls back to the middle`() {
        val none = ClusterMapConfig.Profile(
            codecResolution = ClusterMapConfig.RES_1920x1080, codecWidth = 1920, codecHeight = 1080,
            widthMargin = 0, heightMargin = 360, contentWidth = 1920, contentHeight = 720, density = 160,
            contentInsets = ClusterMapConfig.Insets(top = 330, bottom = 330, left = 900, right = 900),
        )
        assertEquals(ClusterTestCard.MIDDLE, ClusterTestCard.block(none, sideWindow = false))
        val empty = none.copy(contentWidth = 0)
        assertEquals(ClusterTestCard.MIDDLE, ClusterTestCard.block(empty, sideWindow = false))
    }
}
