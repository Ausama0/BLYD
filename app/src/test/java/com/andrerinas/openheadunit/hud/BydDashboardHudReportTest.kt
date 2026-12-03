package com.andrerinas.openheadunit.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BydDashboardHudReportTest {
    private fun line(
        id: Int, name: String?, type: Int? = 5, width: Int = 1920, height: Int = 720, dpi: Int = 160,
        flags: Int = 8, state: Int? = 2, presentation: Boolean = true, valid: Boolean = true, owner: String? = null,
    ) = BydDashboardHudReport.displayLine(id, name, type, width, height, dpi, flags, state, presentation, valid, owner, "com.blyd.auto")

    @Test fun `a DiLink 5_0 dashboard layer is printed in full`() {
        // As DiPlay #1069 lists it: 3:shared_fission_bg_XDJAScreenProjection_0 1920x720 flags=8.
        assertEquals(
            "3: shared_fission_bg_XDJAScreenProjection_0 1920x720 160dpi flags=8 (presentation) type=virtual state=on presentation owner=com.byd.containerservice",
            line(3, "shared_fission_bg_XDJAScreenProjection_0", owner = "com.byd.containerservice"),
        )
    }

    @Test fun `the built in screen keeps its name and its flags are spelled out`() {
        assertEquals(
            "0: Built-in Screen 1920x1080 240dpi flags=131 (protected buffers, secure, trusted) type=internal state=on not-presentation",
            line(0, "Built-in Screen", type = 1, height = 1080, dpi = 240, flags = 131, presentation = false),
        )
    }

    @Test fun `a cast target or an app display is not named`() {
        assertEquals(
            "7: (wireless display) 1920x1080 160dpi flags=8 (presentation) type=wifi state=off presentation",
            line(7, "Living room TV", type = 3, height = 1080, state = 1),
        )
        assertEquals(
            "9: (other) 1280x720 160dpi flags=0 type=virtual state=on not-presentation owner=(an app)",
            line(9, "My recorder", height = 720, width = 1280, flags = 0, presentation = false, owner = "org.example.recorder"),
        )
        // A display the firmware owns keeps its name even without a known hint.
        assertTrue(line(4, "bosdisplay2").startsWith("4: bosdisplay2 "))
        assertTrue(line(5, "car_panel_1", owner = "com.byd.containerservice").startsWith("5: car_panel_1 "))
        assertTrue(line(6, "car_panel_2", owner = "com.blyd.auto").startsWith("6: car_panel_2 "))
    }

    @Test fun `unreadable hidden fields and odd values still give a line`() {
        assertEquals(
            "2: (no name) 800x480 120dpi flags=65544 (presentation, other bits 65536) type=unreadable not-presentation invalid",
            line(2, null, type = null, width = 800, height = 480, dpi = 120, flags = 65544, state = null, presentation = false, valid = false),
        )
        assertEquals("unknown(9)", BydDashboardHudReport.stateName(9))
        assertEquals("type 7", BydDashboardHudReport.typeName(7))
        assertEquals(emptyList<String>(), BydDashboardHudReport.flagNames(0))
    }
}
