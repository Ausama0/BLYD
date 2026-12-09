package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Test

class PingLatenessTest {

    /** A phone whose clock is [aheadMs] ahead of this unit's, stamping in units of 1/[perMs] ms. */
    private fun stamp(sentAtMs: Long, perMs: Long, aheadMs: Long = 5_000_000L) = (sentAtMs + aheadMs) * perMs

    private fun steady(link: PingLateness, perMs: Long, count: Int, delayMs: Long = 20L) {
        for (n in 0 until count) link.onPing(stamp(n * 1_000L, perMs), n * 1_000L + delayMs)
    }

    @Test fun `the unit is read off the first pings`() {
        assertEquals(1_000_000L, PingLateness.unitsPerMs(stamped = 2_000_000_000L, elapsedMs = 2_000L))
        assertEquals(1_000L, PingLateness.unitsPerMs(stamped = 2_000_000L, elapsedMs = 2_000L))
        assertEquals(1L, PingLateness.unitsPerMs(stamped = 2_000L, elapsedMs = 2_000L))
    }

    @Test fun `a ping that came seconds late does not change the unit`() {
        // Two seconds of stamps that took seven to arrive, and seven that arrived within two.
        assertEquals(1_000_000L, PingLateness.unitsPerMs(stamped = 2_000_000_000L, elapsedMs = 7_000L))
        assertEquals(1_000_000L, PingLateness.unitsPerMs(stamped = 7_000_000_000L, elapsedMs = 2_000L))
        assertEquals(1_000L, PingLateness.unitsPerMs(stamped = 2_000_000L, elapsedMs = 7_000L))
        assertEquals(1_000L, PingLateness.unitsPerMs(stamped = 7_000_000L, elapsedMs = 2_000L))
    }

    @Test fun `stamps that are no clock are left alone`() {
        assertEquals(PingLateness.UNREADABLE, PingLateness.unitsPerMs(stamped = 0L, elapsedMs = 2_000L))
        assertEquals(PingLateness.UNREADABLE, PingLateness.unitsPerMs(stamped = -5L, elapsedMs = 2_000L))
        assertEquals(PingLateness.UNREADABLE, PingLateness.unitsPerMs(stamped = 2L, elapsedMs = 2_000L))
        val link = PingLateness()
        for (n in 0 until 10) assertEquals(-1L, link.onPing(42L, n * 1_000L))
        assertEquals(0, link.session().pings)
        assertEquals("", PingLateness.describe(link.session()))
    }

    @Test fun `a steady link has no late pings in either unit`() {
        for (perMs in listOf(1_000L, 1_000_000L)) {
            val link = PingLateness()
            steady(link, perMs, 60)
            val stats = link.session()
            // The first two only find the unit.
            assertEquals(58, stats.pings)
            assertEquals(0, stats.late)
            assertEquals(0L, stats.worstMs)
        }
    }

    @Test fun `a ping the link kept back is counted and the next one on time is not`() {
        val link = PingLateness()
        steady(link, 1_000L, 10)
        assertEquals(1_800L, link.onPing(stamp(10_000L, 1_000L), 10_000L + 20L + 1_800L))
        assertEquals(120L, link.onPing(stamp(11_000L, 1_000L), 11_000L + 20L + 120L))
        assertEquals(0L, link.onPing(stamp(12_000L, 1_000L), 12_000L + 20L))
        val stats = link.session()
        assertEquals(2, stats.late)
        assertEquals(1, stats.veryLate)
        assertEquals(1_800L, stats.worstMs)
    }

    @Test fun `a link that starts slow is measured against its later best`() {
        val link = PingLateness()
        // The first five seconds arrive 300 ms behind what the link then settles to.
        for (n in 0 until 5) link.onPing(stamp(n * 1_000L, 1_000L), n * 1_000L + 320L)
        assertEquals(0, link.session().late)
        link.onPing(stamp(5_000L, 1_000L), 5_000L + 20L)
        assertEquals(300L, link.onPing(stamp(6_000L, 1_000L), 6_000L + 320L))
    }

    @Test fun `a slow drift between the clocks is followed`() {
        val link = PingLateness(windowMs = 10_000L)
        var worst = 0L
        // This unit's clock runs 1 ms fast every second: ten minutes make 600 ms.
        for (n in 0 until 600) {
            val late = link.onPing(stamp(n * 1_000L, 1_000L), n * 1_000L + 20L + n)
            if (late > worst) worst = late
        }
        assertEquals(0, link.session().late)
        assertEquals(true, worst < LinkLateness.LATE_MS)
    }

    @Test fun `a phone clock that starts again is not measured against the old one`() {
        val link = PingLateness()
        steady(link, 1_000L, 10)
        // The stamps begin again far below where they were.
        assertEquals(0L, link.onPing(stamp(0L, 1_000L, aheadMs = 1_000L), 10_000L + 20L))
        assertEquals(0L, link.onPing(stamp(1_000L, 1_000L, aheadMs = 1_000L), 11_000L + 20L))
        assertEquals(0, link.session().late)
    }

    @Test fun `the summary names the count the share and the worst`() {
        assertEquals(
            "phone pings 54, late 11% (over 250ms: 4), worst 1800ms",
            PingLateness.describe(PingLateness.Stats(pings = 54, late = 6, veryLate = 4, worstMs = 1_800L)))
    }
}
