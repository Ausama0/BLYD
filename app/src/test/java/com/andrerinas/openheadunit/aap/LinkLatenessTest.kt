package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkLatenessTest {
    /** The phone's clock is [phoneAheadMs] ahead of this unit's; frame n is stamped at n * 33 ms. */
    private fun stamp(n: Int, phoneAheadMs: Long = 5_000_000L) = (phoneAheadMs + n * 33L) * 1000

    @Test fun `frames that keep the link's best time are not late`() {
        val link = LinkLateness()
        for (n in 0 until 100) assertEquals(0L, link.onFrame(stamp(n), arrivalMs = 1_000L + n * 33L, size = 4_000))
        val session = link.session()
        assertEquals(100, session.frames)
        assertEquals(0, session.late)
        assertEquals(0L, session.worstMs)
    }

    @Test fun `a frame held up on the way is late by how long it was held`() {
        val link = LinkLateness()
        for (n in 0 until 10) link.onFrame(stamp(n), 1_000L + n * 33L, 4_000)
        assertEquals(180L, link.onFrame(stamp(10), 1_000L + 10 * 33L + 180L, 4_000))
        assertEquals(1, link.session().late)
        assertEquals(0, link.session().veryLate)
        assertEquals(300L, link.onFrame(stamp(11), 1_000L + 11 * 33L + 300L, 4_000))
        assertEquals(1, link.session().veryLate)
        assertEquals(300L, link.session().worstMs)
    }

    // The two clocks share no zero: only the difference between frames means anything.
    @Test fun `the phone's clock can be anywhere`() {
        for (ahead in listOf(-9_000_000_000L, 0L, 77L, 9_000_000_000L)) {
            val link = LinkLateness()
            link.onFrame(stamp(0, ahead), 500L, 1_000)
            assertEquals(40L, link.onFrame(stamp(1, ahead), 500L + 33L + 40L, 1_000))
        }
    }

    @Test fun `a session that starts on a slow link is measured against its later best`() {
        val link = LinkLateness()
        // The first second arrives 200 ms behind what the link then settles to.
        for (n in 0 until 30) link.onFrame(stamp(n), 1_200L + n * 33L, 4_000)
        assertEquals(0, link.session().late)
        link.onFrame(stamp(30), 1_000L + 30 * 33L, 4_000)
        // From here the best case is the settled one.
        assertEquals(200L, link.onFrame(stamp(31), 1_200L + 31 * 33L, 4_000))
    }

    @Test fun `a slow drift between the clocks is followed`() {
        val link = LinkLateness(windowMs = 1_000L)
        // This unit's clock runs 1 ms fast every 100 ms: after 60 s the difference has grown 600 ms.
        var worst = 0L
        for (n in 0 until 1_800) {
            val sent = n * 33L
            val late = link.onFrame(stamp(n), 1_000L + sent + sent / 100, 4_000)
            if (late > worst) worst = late
        }
        assertTrue("drift read as lateness: $worst ms", worst < LinkLateness.LATE_MS)
        assertEquals(0, link.session().late)
    }

    @Test fun `a restarted stream is not measured against the old one`() {
        val link = LinkLateness()
        for (n in 0 until 10) link.onFrame(stamp(n), 1_000L + n * 33L, 4_000)
        // The encoder restarts and stamps from a much earlier time.
        val restarted = stamp(0, phoneAheadMs = 1_000L)
        assertEquals(0L, link.onFrame(restarted, 2_000L, 4_000))
    }

    @Test fun `an interval reports what happened since the last one`() {
        val link = LinkLateness()
        for (n in 0 until 150) link.onFrame(stamp(n), 1_000L + n * 33L + if (n == 149) 120L else 0L, 5_000)
        val first = link.takeInterval()
        assertEquals(150, first.frames)
        assertEquals(1, first.late)
        assertEquals(120L, first.worstMs)
        // 150 frames of 5000 bytes in 5 s is 1200 kbit/s.
        assertEquals(1_200L, first.kbps(5_000L))
        val second = link.takeInterval()
        assertEquals(0, second.frames)
        assertEquals(150, link.session().frames)
    }

    @Test fun `a link is too slow when more than 15 percent of a real session came late`() {
        fun stats(frames: Int, late: Int) = LinkLateness.Stats(frames, late, 0, 300L, late * 150L, 1_000_000L)
        assertFalse(LinkLateness.tooSlow(stats(frames = 3_000, late = 450)))
        assertTrue(LinkLateness.tooSlow(stats(frames = 3_000, late = 480)))
        // Under a minute of video says nothing.
        assertFalse(LinkLateness.tooSlow(stats(frames = 1_000, late = 900)))
    }

    @Test fun `frames that are seconds behind are not by themselves held against the link`() {
        // The first car, 2026-12-08: 4 to 7% of its frames more than a quarter of a second behind,
        // the worst 4.8 s, on a link that was never silent for 1.2 s. They may have been kept back
        // by the phone across a still screen, which is not the link's doing.
        val stats = LinkLateness.Stats(3_000, 300, 210, 4_840L, 300_000L, 4_000_000L)
        assertEquals(7, stats.veryLatePercent)
        assertFalse(LinkLateness.tooSlow(stats))
        assertEquals(0, LinkLateness.Stats(0, 0, 0, 0L, 0L, 0L).veryLatePercent)
    }

    @Test fun `the summary names the bit rate and the late share`() {
        val text = LinkLateness.describe(LinkLateness.Stats(3_000, 300, 30, 412L, 60_000L, 12_500_000L), seconds = 100)
        assertEquals("link 1000 kbit/s, frames late 10% (over 250ms: 1%), mean 20ms, worst 412ms", text)
        assertEquals("", LinkLateness.describe(LinkLateness.Stats(0, 0, 0, 0L, 0L, 0L), seconds = 3))
    }

    // The decoder paces by how fast the phone makes frames (DirectPathPacer), and the link must
    // not be able to change that reading by bunching frames up.
    @Test fun `the phone's frame interval is read from its stamps, however the link delivers them`() {
        val link = LinkLateness()
        assertEquals(0L, link.sourceIntervalUs)
        // 30 fps delivered in pairs: both frames of a pair arrive together.
        for (n in 0 until 60) link.onFrame(stamp(n), 1_000L + (n / 2) * 66L, 4_000)
        assertEquals(33_000L, link.sourceIntervalUs)
    }

    @Test fun `a pause in the picture counts as a long step and is soon forgotten`() {
        val link = LinkLateness()
        var at = 5_000_000_000L
        repeat(60) { link.onFrame(at, 1_000L, 4_000); at += 16_667L }
        assertEquals(16_667L, link.sourceIntervalUs)
        at += 3_000_000L   // three seconds of a still screen
        link.onFrame(at, 4_000L, 4_000)
        assertTrue("one pause leaves a 60 fps picture reading as fast", link.sourceIntervalUs < 23_000L)
        repeat(30) { at += 16_667L; link.onFrame(at, 4_000L, 4_000) }
        assertTrue(link.sourceIntervalUs in 16_667L..17_200L)
    }
}
