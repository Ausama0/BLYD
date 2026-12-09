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

    @Test
    fun `one offer reads as it always did`() {
        assertEquals("H.264 1280x720 30 fps", SessionTrace.describeVideo("H.264 1280x720", listOf(30), null))
        assertEquals("H.264 1920x1080 60 fps", SessionTrace.describeVideo("H.264 1920x1080", listOf(60), 0))
    }

    @Test
    fun `two offers name what the phone took`() {
        assertEquals("H.264 1280x720 offered at 60/30 fps", SessionTrace.describeVideo("H.264 1280x720", listOf(60, 30), null))
        assertEquals("H.264 1280x720 60 fps (the phone's pick of 60/30)", SessionTrace.describeVideo("H.264 1280x720", listOf(60, 30), 0))
        assertEquals("H.264 1280x720 30 fps (the phone's pick of 60/30)", SessionTrace.describeVideo("H.264 1280x720", listOf(60, 30), 1))
        // An index the phone made up is not read as an offer.
        assertEquals("H.264 1280x720 offered at 60/30 fps", SessionTrace.describeVideo("H.264 1280x720", listOf(60, 30), 5))
    }

    @Test
    fun `the link's numbers close the summary, where a cut costs least`() {
        val line = SessionTrace.summary(
            "wireless over local_hotspot", 100, "video shown", "H.264 1280x720 60 fps (the phone's pick of 60/30)",
            "none", "BLYD closing it", 5800, link = "link 1100 kbit/s, frames late 2% (over 250ms: 0%), mean 9ms, worst 140ms",
        )
        assertTrue(line, line.endsWith("frames 5800; link 1100 kbit/s, frames late 2% (over 250ms: 0%), mean 9ms, worst 140ms."))
    }

    @Test fun `the phone's pings close the summary when they were measured`() {
        val with = SessionTrace.summary(
            "wireless over wifi_direct", 61, "video shown", "H.264 1280x720 30 fps", "none", "the phone", 1158,
            link = "link 510 kbit/s, frames late 9% (over 250ms: 4%), mean 89ms, worst 4182ms",
            pings = "phone pings 58, late 0% (over 250ms: 0), worst 41ms",
        )
        assertTrue(with, with.endsWith(
            "frames 1158; link 510 kbit/s, frames late 9% (over 250ms: 4%), mean 89ms, worst 4182ms; " +
                "phone pings 58, late 0% (over 250ms: 0), worst 41ms."))
        // Without them the line is what it was.
        val without = SessionTrace.summary("USB", 3, "connected", null, null, null, 0, link = "link 1 kbit/s")
        assertTrue(without, without.endsWith("frames 0; link 1 kbit/s."))
        assertTrue(SessionTrace.summary("USB", 3, "connected", null, null, null, 0).endsWith("frames 0."))
    }
}
