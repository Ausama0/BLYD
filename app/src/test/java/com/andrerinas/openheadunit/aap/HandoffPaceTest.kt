package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.aap.HandoffPace.Learned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffPaceTest {
    private val minute = 60_000L
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun choose(learned: Learned = Learned(), appHotspot: Boolean = true, boost: Boolean = true, at: Long = now) =
        HandoffPace.choose(appHotspot, boost, learned, at)

    private fun after(
        pace: HandoffPace.Pace,
        landed: Boolean,
        learned: Learned = Learned(),
        detailsSent: Boolean = true,
        at: Long = now,
    ) = HandoffPace.after(pace, detailsSent, landed, learned, at)

    @Test fun `the app hotspot is walked through quickly`() {
        val pace = choose()
        assertTrue(pace.quick)
        assertEquals(150L, pace.firstWakeDelayMs)
        assertEquals(100L, pace.detailsDelayMs)
    }

    // The 2 s and the 1 s every route had up to 1.0.6: 3.0 s of a 10.2 s connection on the Seal 6.
    @Test fun `every other route keeps the pace it had`() {
        assertEquals(HandoffPace.STEADY, choose(appHotspot = false))
        // Whatever the app hotspot has learned, and without using up its steady stand-in.
        val resting = Learned(restingSinceMs = now - 1_000)
        assertEquals(HandoffPace.STEADY, choose(resting, appHotspot = false))
        assertNull(after(HandoffPace.STEADY, landed = true, learned = resting))
        assertEquals(2_000L, HandoffPace.STEADY.firstWakeDelayMs)
        assertEquals(1_000L, HandoffPace.STEADY.detailsDelayMs)
    }

    @Test fun `the boost switch off gives the app hotspot the old pace`() {
        assertEquals(HandoffPace.STEADY, choose(boost = false))
        assertEquals(HandoffPace.STEADY, choose(Learned(restingSinceMs = now - 1_000), boost = false))
    }

    @Test fun `the attempt after a quick miss takes the steady pace`() {
        val missed = after(HandoffPace.QUICK, landed = false)!!
        assertEquals(now, missed.restingSinceMs)
        assertEquals(0, missed.strikes)

        val next = choose(missed, at = now + 20_000)
        assertEquals(HandoffPace.REST, next)
        assertFalse(next.quick)
        assertEquals(2_000L, next.firstWakeDelayMs)
        assertEquals(1_000L, next.detailsDelayMs)
    }

    @Test fun `on a car where the quick pace has never landed one strike sets it aside`() {
        val missed = after(HandoffPace.QUICK, landed = false)!!
        val struck = after(HandoffPace.REST, landed = true, learned = missed, at = now + 30_000)!!
        assertEquals(1, struck.strikes)
        assertEquals(now + 30_000, struck.lastStrikeAtMs)
        assertEquals(0L, struck.restingSinceMs)
        assertEquals(HandoffPace.STEADY, choose(struck, at = now + minute))
        assertEquals(HandoffPace.STEADY, choose(struck, at = now + 6 * day))
    }

    @Test fun `after a week the quick pace gets another try`() {
        assertTrue(choose(Learned(strikes = 1, lastStrikeAtMs = now), at = now + 7 * day).quick)
    }

    @Test fun `a try that strikes again keeps the steady pace for a month`() {
        val again = Learned(strikes = 2, lastStrikeAtMs = now)
        assertEquals(HandoffPace.STEADY, choose(again, at = now + 29 * day))
        assertTrue(choose(again, at = now + 30 * day).quick)
    }

    @Test fun `on a car where the quick pace has landed one strike changes nothing`() {
        val proven = after(HandoffPace.QUICK, landed = true)!!
        assertTrue(proven.proven)
        val missed = after(HandoffPace.QUICK, landed = false, learned = proven)!!
        val struck = after(HandoffPace.REST, landed = true, learned = missed, at = now + 30_000)!!
        assertEquals(1, struck.strikes)
        assertTrue(choose(struck, at = now + minute).quick)
    }

    @Test fun `two strikes with no quick landing between them set it aside there too`() {
        var learned = Learned(proven = true)
        repeat(2) { n ->
            val at = now + n * day
            learned = after(HandoffPace.QUICK, landed = false, learned = learned, at = at)!!
            learned = after(HandoffPace.REST, landed = true, learned = learned, at = at + 30_000)!!
        }
        assertEquals(2, learned.strikes)
        assertEquals(HandoffPace.STEADY, choose(learned, at = now + 2 * day))
        assertTrue(choose(learned, at = now + day + 30_000 + 7 * day).quick)
    }

    @Test fun `a quick landing clears the strikes and proves the pace`() {
        val before = Learned(strikes = 1, lastStrikeAtMs = now - day, proven = true)
        val cleared = after(HandoffPace.QUICK, landed = true, learned = before)!!
        assertEquals(0, cleared.strikes)
        assertTrue(cleared.proven)
        assertTrue(after(HandoffPace.QUICK, landed = true)!!.proven)
    }

    @Test fun `one unlucky attempt on a car where it works costs nothing`() {
        var learned = Learned(proven = true)
        learned = after(HandoffPace.QUICK, landed = false, learned = learned)!!
        learned = after(HandoffPace.REST, landed = true, learned = learned, at = now + 30_000)!!
        assertTrue(choose(learned, at = now + day).quick)
        learned = after(HandoffPace.QUICK, landed = true, learned = learned, at = now + day)!!
        assertEquals(0, learned.strikes)
        assertEquals(0L, learned.restingSinceMs)
    }

    // A phone with its Wi-Fi off: every attempt misses, whatever the pace.
    @Test fun `a steady attempt that gets no session either takes the blame off the quick pace`() {
        val missed = after(HandoffPace.QUICK, landed = false)!!
        val both = after(HandoffPace.REST, landed = false, learned = missed, at = now + 30_000)!!
        assertEquals(0, both.strikes)
        // Steady until something lands, as 1.0.6 would be.
        assertEquals(HandoffPace.REST, choose(both, at = now + minute))
        val again = after(HandoffPace.REST, landed = false, learned = both, at = now + 2 * minute)!!
        assertEquals(HandoffPace.REST, choose(again, at = now + 2 * minute))

        // The Wi-Fi comes back and the next attempt lands, well inside the five minutes: no strike.
        val landed = after(HandoffPace.REST, landed = true, learned = again, at = now + 3 * minute)!!
        assertEquals(0, landed.strikes)
        assertEquals(0L, landed.restingSinceMs)
        assertTrue(choose(landed, at = now + 4 * minute).quick)
    }

    @Test fun `a steady landing long after the quick miss proves nothing`() {
        val missed = after(HandoffPace.QUICK, landed = false)!!
        // The next drive.
        val later = after(HandoffPace.REST, landed = true, learned = missed, at = now + 8 * 60 * minute)!!
        assertEquals(0, later.strikes)
        assertEquals(0L, later.restingSinceMs)
        // Just inside the window still counts.
        assertEquals(1, after(HandoffPace.REST, landed = true, learned = missed, at = now + 5 * minute)!!.strikes)
        assertEquals(0, after(HandoffPace.REST, landed = true, learned = missed, at = now + 5 * minute + 1)!!.strikes)
        // A landing stamped before the miss, because the clock went backwards, does not.
        assertEquals(0, after(HandoffPace.REST, landed = true, learned = missed, at = now - minute)!!.strikes)
    }

    @Test fun `an attempt that never sent the Wi-Fi details says nothing about the pace`() {
        assertNull(after(HandoffPace.QUICK, landed = false, detailsSent = false))
        val missed = after(HandoffPace.QUICK, landed = false)!!
        // The steady stand-in is still owed: the next attempt takes it again.
        assertNull(after(HandoffPace.REST, landed = true, learned = missed, detailsSent = false))
        assertEquals(HandoffPace.REST, choose(missed))
    }

    @Test fun `a steady attempt that stands in for nothing says nothing`() {
        val held = Learned(strikes = 1, lastStrikeAtMs = now - day)
        assertNull(after(HandoffPace.STEADY, landed = false, learned = held))
        assertNull(after(HandoffPace.STEADY, landed = true, learned = held))
    }

    @Test fun `a clock that went backwards keeps the steady pace`() {
        assertEquals(HandoffPace.STEADY, choose(Learned(strikes = 1, lastStrikeAtMs = now + day)))
        // But makes nothing up: below the limit the quick pace stays.
        assertTrue(choose(Learned(strikes = 1, lastStrikeAtMs = now + day, proven = true)).quick)
        assertTrue(choose(Learned(lastStrikeAtMs = now + day)).quick)
    }

    // Open Headunit a0117bbe: a phone still on the network opens its session by itself, about a
    // second after WifiStartRequest, and details sent before that is seen start a reconnect loop.
    @Test fun `the quick pause before the details is only for a network no phone can be on yet`() {
        assertEquals(100L, HandoffPace.detailsDelayMs(HandoffPace.QUICK, networkHandedOverBefore = false))
        assertEquals(1_000L, HandoffPace.detailsDelayMs(HandoffPace.QUICK, networkHandedOverBefore = true))
    }

    @Test fun `the steady pause is the same second either way`() {
        for (pace in listOf(HandoffPace.STEADY, HandoffPace.REST)) {
            assertEquals(1_000L, HandoffPace.detailsDelayMs(pace, networkHandedOverBefore = false))
            assertEquals(1_000L, HandoffPace.detailsDelayMs(pace, networkHandedOverBefore = true))
        }
    }

    @Test fun `each pace says what it is in the report`() {
        assertEquals("quick", HandoffPace.QUICK.label)
        assertEquals("steady", HandoffPace.STEADY.label)
        assertEquals("steady, after a quick miss", HandoffPace.REST.label)
    }

    /**
     * A car on which every quick attempt gets no session and every steady one lands, connecting
     * once a day: how many attempts failed on each day's connection. Retries come 25 s apart and
     * each attempt ends 10 s after it starts.
     */
    private fun failedAttemptsPerDay(start: Learned, days: Int): List<Int> {
        var learned = start
        return (0 until days).map { n ->
            var at = now + n * day
            var failed = 0
            while (true) {
                val pace = choose(learned, at = at)
                val landed = !pace.quick
                after(pace, landed, learned, at = at + 10_000)?.let { learned = it }
                if (landed) break
                failed++
                at += 25_000
            }
            failed
        }
    }

    // The case a quick retry would hide: it is the first attempt of a connection that fails.
    @Test fun `a car the quick pace does not work on pays one failed attempt, then one a week later, then one a month`() {
        val failed = failedAttemptsPerDay(Learned(), days = 70)
        assertTrue("never two failed attempts on one connection", failed.all { it <= 1 })
        // Each steady period runs from its strike, 35 s into the day, so the next try is a day on.
        assertEquals(listOf(0, 8, 39), failed.indices.filter { failed[it] == 1 })
    }

    @Test fun `a car it stops working on is set aside on the second day`() {
        val failed = failedAttemptsPerDay(Learned(proven = true), days = 12)
        assertTrue("never two failed attempts on one connection", failed.all { it <= 1 })
        assertEquals(listOf(0, 1, 9), failed.indices.filter { failed[it] == 1 })
    }

    // Seal 6, BLYD 1.0.5: the home screen's wake arrived 0.3 s after the Wi-Fi details went out,
    // reconnected Bluetooth across the phone's join and held that link for 20 s of the stream.
    @Test fun `a wake is held back while the phone is joining the Wi-Fi`() {
        assertTrue(HandoffPace.wakeWouldInterrupt(sessionUp = false, handshakeAgeMs = null, sinceDetailsMs = 300))
    }

    @Test fun `a wake is held back while the Bluetooth exchange is young`() {
        assertTrue(HandoffPace.wakeWouldInterrupt(sessionUp = false, handshakeAgeMs = 1_200, sinceDetailsMs = null))
    }

    @Test fun `a wake is held back once the session is up`() {
        assertTrue(HandoffPace.wakeWouldInterrupt(sessionUp = true, handshakeAgeMs = null, sinceDetailsMs = null))
    }

    @Test fun `Connect stays the way out of a stuck attempt`() {
        // Waiting for a network that never comes (up to 60 s), or a phone that never joins.
        assertFalse(HandoffPace.wakeWouldInterrupt(sessionUp = false, handshakeAgeMs = 10_000, sinceDetailsMs = null))
        assertFalse(HandoffPace.wakeWouldInterrupt(sessionUp = false, handshakeAgeMs = null, sinceDetailsMs = 12_000))
    }

    @Test fun `with nothing in progress a wake goes out`() {
        assertFalse(HandoffPace.wakeWouldInterrupt(sessionUp = false, handshakeAgeMs = null, sinceDetailsMs = null))
    }
}
