package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.utils.report.IssueLinkBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SessionTraceTest {
    @Test
    fun `the summary leads with the cause`() {
        val line = SessionTrace.summary(
            route = "wireless over local_hotspot", seconds = 7, reached = "service discovery",
            video = "H.264 1280x720 30 fps", carSensors = "none", cause = "the phone saying goodbye (USER_SELECTION)",
            framesShown = 0,
        )
        assertEquals(
            "Session summary: ended by the phone saying goodbye (USER_SELECTION) after 7s; wireless over local_hotspot; " +
                "got to service discovery; video H.264 1280x720 30 fps; car sensors none; frames 0.",
            line,
        )
    }

    @Test
    fun `a session with nothing noted still says so`() {
        val line = SessionTrace.summary("USB", 0, "connected", null, null, null, 0)
        assertTrue(line.startsWith("Session summary: ended by unknown after 0s; USB; got to connected"))
    }

    @Test
    fun `the QR report keeps the summary line and its cause`() {
        val line = SessionTrace.summary(
            "wireless over local_hotspot", 12, "service discovery", "H.265 1920x1080 30 fps",
            "car_speed+gear+parking_brake", "the phone closing the connection", 0,
        )
        val kept = IssueLinkBuilder.keyLines("1764866473000 [4] $line", TimeZone.getTimeZone("UTC"))
        assertEquals(1, kept.size)
        assertTrue(kept[0], kept[0].contains("ended by the phone closing the connection after 12s"))
    }
}
