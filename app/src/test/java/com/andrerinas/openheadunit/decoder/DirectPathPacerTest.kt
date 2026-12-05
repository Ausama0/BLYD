package com.andrerinas.openheadunit.decoder

import com.andrerinas.openheadunit.decoder.DirectPathPacer.How
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPathPacerTest {
    private val refresh = 16_666_666L
    private val margin = DirectPathPacer.MARGIN_NS
    private val thirty = 33_333_333L
    private val sixty = 16_666_666L

    /** One frame through the pacer: when it went to the compositor and how. */
    private class Sent(val atNs: Long, val shownAtNs: Long, val how: How)

    /**
     * Feeds frames that become ready at [arrivals] and returns what was done with each.
     * [wakesLate] is how late the thread wakes from a hold, per frame.
     */
    private fun run(
        arrivals: List<Long>,
        source: Long,
        pacer: DirectPathPacer = DirectPathPacer(60f),
        wakesLate: (Int) -> Long = { 0L },
    ): List<Sent> {
        var clock = 0L
        return arrivals.mapIndexed { i, arrival ->
            clock = maxOf(clock, arrival)
            val plan = pacer.plan(clock, source)
            when (plan.how) {
                How.SKIP -> Sent(clock, -1L, How.SKIP)
                How.STAMP -> { pacer.released(plan, clock); Sent(clock, plan.targetNs, How.STAMP) }
                else -> {
                    if (plan.how == How.HOLD) clock = plan.targetNs + wakesLate(i)
                    pacer.released(plan, clock)
                    Sent(clock, clock, plan.how)
                }
            }
        }
    }

    @Test fun `thirty fps on a sixty hertz panel is sparse and sixty fps is not`() {
        val pacer = DirectPathPacer(60f)
        assertTrue(pacer.sparse(thirty))
        assertFalse(pacer.sparse(sixty))
        assertFalse(pacer.sparse(20_000_000L))   // 50 fps
        assertTrue(pacer.sparse(25_000_000L))    // 40 fps
        assertTrue("not known yet is the method that cannot lose a frame", pacer.sparse(0L))
    }

    @Test fun `the first frame and a frame after a pause go out at once`() {
        for (source in listOf(thirty, sixty)) {
            val out = run(listOf(1_000L, 1_000L + 5 * refresh, 1_000L + 20 * refresh), source)
            assertTrue(out.all { it.how == How.AT_ONCE })
        }
    }

    // What the stamps could not promise: the two frames of a pair reach the compositor more than
    // one whole refresh apart, so it can never find both waiting.
    @Test fun `on a thirty fps picture the second frame of a pair is kept back for one refresh and a little`() {
        val out = run(listOf(0L, 100_000L), thirty)
        assertEquals(How.AT_ONCE, out[0].how)
        assertEquals(How.HOLD, out[1].how)
        assertEquals(refresh + margin, out[1].atNs)
    }

    @Test fun `a thirty fps picture arriving in pairs loses no time to the next pair`() {
        val pair = 4 * refresh
        val arrivals = (0 until 40).map { (it / 2) * pair + (it % 2) * 50_000L }
        val out = run(arrivals, thirty)
        for (i in out.indices step 2) assertEquals("pair ${i / 2} starts on arrival", arrivals[i], out[i].atNs)
        for (i in 1 until out.size) assertTrue("frame $i is a refresh after the one before", out[i].atNs - out[i - 1].atNs > refresh)
    }

    @Test fun `wake-ups that come a little late do not add up through a burst`() {
        val out = run(List(4) { 0L }, thirty) { 400_000L }
        // Each frame is counted from where the one before was meant to go, not from where it went.
        assertEquals(3 * (refresh + margin) + 400_000L, out[3].atNs)
        for (i in 1 until out.size) assertTrue(out[i].atNs - out[i - 1].atNs >= refresh + margin - 400_000L)
    }

    @Test fun `a wake-up that comes really late moves the spacing with it`() {
        val out = run(listOf(0L, 10_000L, 20_000L), thirty) { if (it == 1) 6_000_000L else 0L }
        // The second frame went 6 ms after it was meant to; the third keeps its refresh from that.
        assertTrue(out[2].atNs - out[1].atNs >= refresh - DirectPathPacer.LATE_WAKE_NS)
    }

    @Test fun `a burst on a thirty fps picture is spread a refresh and a little apart`() {
        val out = run(listOf(0L, 10_000L, 20_000L, 30_000L), thirty)
        assertEquals(listOf(0L, refresh + margin, 2 * (refresh + margin), 3 * (refresh + margin)), out.map { it.atNs })
    }

    // At the panel's own rate the stamps are the better tool, and they are FrameReleasePacer's:
    // nothing is kept back in this app, the compositor is told when.
    @Test fun `a sixty fps picture is stamped exactly as before and never held`() {
        val pacer = DirectPathPacer(60f)
        val stock = FrameReleasePacer(60f)
        var seed = 12345L
        var now = 1_000_000_000L
        repeat(2_000) {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            now += refresh + ((seed ushr 40) % 7_000_000L) - 3_000_000L   // 60 fps with a few ms of jitter
            val plan = pacer.plan(now, sixty)
            val expected = stock.schedule(now)
            if (expected == null) {
                assertEquals(How.SKIP, plan.how)
            } else {
                assertTrue(plan.how == How.STAMP || plan.how == How.AT_ONCE)
                assertEquals(expected, plan.targetNs)
                pacer.released(plan, now)
            }
        }
    }

    @Test fun `a sixty fps picture with more than two refreshes stamped ahead skips a frame`() {
        val out = run(listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L), sixty)
        assertEquals(listOf(How.AT_ONCE, How.STAMP, How.STAMP, How.SKIP, How.SKIP), out.map { it.how })
        assertEquals(refresh, out[1].shownAtNs)
        assertEquals(2 * refresh, out[2].shownAtNs)
    }

    // The picture slows from 60 to 30 (the phone's animation ended) with a frame still stamped
    // ahead: the next one is held until that stamp is a refresh old, so the two cannot meet.
    @Test fun `going from stamps to holding keeps a refresh after the last stamp`() {
        val pacer = DirectPathPacer(60f)
        pacer.released(DirectPathPacer.Plan(How.AT_ONCE, 0L), 0L)
        val stamped = pacer.plan(1_000L, sixty)
        assertEquals(How.STAMP, stamped.how)
        pacer.released(stamped, 1_000L)
        val next = pacer.plan(2_000L, thirty)
        assertEquals(How.HOLD, next.how)
        assertEquals(stamped.targetNs + refresh + margin, next.targetNs)
    }

    // Why a burst can be shown whole on a 30 fps picture: it goes out one per refresh while new
    // frames come one per two, so the picture is level again shortly after.
    @Test fun `after a burst a thirty fps picture is level again within a few frames`() {
        val frame = 2 * refresh
        // Four frames at once (a 120 ms silence), then the picture goes on at its own pace.
        val arrivals = List(DirectPathPacer.SPARSE_KEEP) { 0L } + (1..10).map { it * frame }
        val out = run(arrivals, thirty)
        val behind = out.mapIndexed { i, sent -> sent.atNs - arrivals[i] }
        assertTrue("the last frame of the burst waits three refreshes", behind[3] <= 3 * (refresh + margin))
        assertTrue("nothing waits longer than that", behind.all { it <= 3 * (refresh + margin) })
        assertEquals("level again by the fourth frame after the burst", 0L, behind[7])
        for (i in 1 until out.size) assertTrue(out[i].atNs - out[i - 1].atNs > refresh)
    }

    @Test fun `a refresh rate that cannot be right is read as sixty`() {
        assertEquals(refresh, DirectPathPacer(0f).intervalNs)
        assertEquals(refresh, DirectPathPacer(Float.NaN).intervalNs)
        assertEquals(1_000_000_000L / 90, DirectPathPacer(90f).intervalNs)
    }
}
