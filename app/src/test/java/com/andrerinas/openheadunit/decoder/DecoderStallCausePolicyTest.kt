package com.andrerinas.openheadunit.decoder

import com.andrerinas.openheadunit.decoder.DecoderStallCausePolicy.Cause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three causes and the two gates. The numbers in the "measured" cases are the UNISOC MT50 round
 * that motivated the class - a stall detected 4s after the codec was rebuilt, then every ten seconds
 * after that.
 */
class DecoderStallCausePolicyTest {

    private val idleThreshold = 2000L

    private fun classify(
        stallGapMs: Long = 10_000L,
        inputIdleGapMs: Long = 0L,
        keyframeDecodedSinceStart: Boolean = false,
        sessionHasRendered: Boolean = true,
    ) = DecoderStallCausePolicy.classify(
        stallGapMs, inputIdleGapMs, idleThreshold, keyframeDecodedSinceStart, sessionHasRendered
    )

    @Test
    fun `a phone that has stopped sending is not a decoder fault`() {
        assertEquals(Cause.PHONE_IDLE, classify(inputIdleGapMs = idleThreshold + 1))
        // Decided before anything else, so it holds whatever the codec's own state looks like.
        assertEquals(
            Cause.PHONE_IDLE,
            classify(inputIdleGapMs = 30_000L, keyframeDecodedSinceStart = true, sessionHasRendered = false)
        )
    }

    @Test
    fun `a rebuilt codec that has had no keyframe is starved, not stalled`() {
        // The measured shape: 2s, then 5.5s, then 10s of nothing out while input flowed at ~50fps.
        listOf(2005L, 5524L, 10_001L).forEach {
            assertEquals("stallGap=$it", Cause.STARVED_OF_KEYFRAME, classify(stallGapMs = it))
        }
    }

    @Test
    fun `a codec that has had its keyframe and still produces nothing is stalled`() {
        assertEquals(Cause.STALLED, classify(keyframeDecodedSinceStart = true))
    }

    @Test
    fun `a keyframe that was fed but never decoded still counts as starvation`() {
        // The case that reopened the wedge: an access unit that lost a middle fragment keeps its
        // parameter sets and IDR slice at the head, so it scans as a keyframe and is fed like one,
        // and the codec produces nothing from it. The caller passes what came *out*, so this reads
        // exactly like the codec never having had one - which is the answer that asks for a real
        // keyframe instead of rebuilding for it.
        assertEquals(Cause.STARVED_OF_KEYFRAME, classify(keyframeDecodedSinceStart = false))
        // And the patience bound still applies to it, so a codec that is genuinely dead is not
        // waited on forever just because every keyframe it was handed arrived broken.
        assertEquals(
            Cause.STALLED,
            classify(
                keyframeDecodedSinceStart = false,
                stallGapMs = DecoderStallCausePolicy.KEYFRAME_STARVATION_PATIENCE_MS
            )
        )
    }

    @Test
    fun `a cold start stays on the rebuild path`() {
        // Deliberate. Before anything has rendered the codec type is still a guess, and the rebuild
        // is what reaches the one-time fallback to the other codec. Calling that starvation would
        // leave a device with a broken HEVC component waiting fifteen seconds for a keyframe it
        // could not decode anyway.
        assertEquals(Cause.STALLED, classify(sessionHasRendered = false))
    }

    @Test
    fun `patience runs out and the ordinary path resumes`() {
        val patience = DecoderStallCausePolicy.KEYFRAME_STARVATION_PATIENCE_MS
        assertEquals(Cause.STARVED_OF_KEYFRAME, classify(stallGapMs = patience - 1))
        assertEquals(Cause.STALLED, classify(stallGapMs = patience))
    }

    @Test
    fun `patience clears every mechanism meant to resolve the starvation`() {
        // If it did not, the rebuild would pre-empt the repair it is waiting for. The focus cycle
        // produces a keyframe 0.52-0.78s after the release and the warm-relaunch path escalates at
        // 850ms; both have room to spare inside this.
        assertTrue(DecoderStallCausePolicy.KEYFRAME_STARVATION_PATIENCE_MS >= 10_000L)
        // And well short of the phone's own ~69s cadence, so this is a wait for a keyframe we asked
        // for, never a wait for the scheduled one.
        assertTrue(DecoderStallCausePolicy.KEYFRAME_STARVATION_PATIENCE_MS < 60_000L)
    }

    // --- BLYD 1.0.8: silence is a stall only when pictures went unanswered for the whole threshold ---

    private fun classifyWaiting(waitedMs: Long, frames: Int, inputIdleGapMs: Long = 0L) =
        DecoderStallCausePolicy.classify(
            stallGapMs = 2017L, inputIdleGapMs = inputIdleGapMs, inputIdleThresholdMs = idleThreshold,
            keyframeDecodedSinceStart = true, sessionHasRendered = true,
            unansweredInputMs = waitedMs, unansweredFrames = frames,
        )

    @Test
    fun `a frame that ends a still screen just before the clock runs out is not a stall`() {
        // The car's case of 2026-12-08: no picture for 2017 ms, and a frame the codec had held for
        // a few milliseconds. The old rule rebuilt the codec here.
        assertEquals(Cause.AWAITING_OUTPUT, classifyWaiting(waitedMs = 12L, frames = 1))
        assertEquals(Cause.AWAITING_OUTPUT, classifyWaiting(waitedMs = idleThreshold - 1, frames = 60))
    }

    @Test
    fun `a decoder that keeps one frame back is not stalled by the frame that ends a pause`() {
        // Its oldest unanswered picture is as old as the pause; the one that ended it makes two.
        assertEquals(Cause.AWAITING_OUTPUT, classifyWaiting(waitedMs = 9_000L, frames = 2))
    }

    @Test
    fun `a codec answering nothing while pictures keep going in is still a stall`() {
        assertEquals(Cause.STALLED, classifyWaiting(waitedMs = idleThreshold, frames = 60))
        assertEquals(Cause.STALLED, classifyWaiting(waitedMs = 7_500L, frames = DecoderStallCausePolicy.MIN_UNANSWERED_FRAMES))
    }

    @Test
    fun `an answering codec whose frames are skipped at render is not rebuilt`() {
        assertEquals(Cause.AWAITING_OUTPUT, classifyWaiting(waitedMs = 0L, frames = 0))
    }

    @Test
    fun `a quiet phone comes first whatever is waiting`() {
        assertEquals(Cause.PHONE_IDLE, classifyWaiting(waitedMs = 9_000L, frames = 60, inputIdleGapMs = idleThreshold + 1))
    }

    @Test
    fun `starvation after a rebuild is still named once its pictures have waited`() {
        val cause = DecoderStallCausePolicy.classify(
            stallGapMs = 4_000L, inputIdleGapMs = 0L, inputIdleThresholdMs = idleThreshold,
            keyframeDecodedSinceStart = false, sessionHasRendered = true,
            unansweredInputMs = 4_000L, unansweredFrames = 120,
        )
        assertEquals(Cause.STARVED_OF_KEYFRAME, cause)
    }

    @Test
    fun `the watchdog's own two second grid cannot rebuild a healthy decoder`() {
        // The caller restarts its clock every threshold while the phone is idle. Whenever a frame
        // then arrives, the pass that finds the clock run out sees a codec that has had the frame
        // for less than one decode: every arrival time in the last 100 ms before the mark.
        val tracker = UnansweredInput()
        for (arrivalBeforeMark in 1L..100L) {
            tracker.forget()
            val mark = 10_000L
            tracker.onInput(mark - arrivalBeforeMark)
            val now = mark + 17L
            val cause = DecoderStallCausePolicy.classify(
                stallGapMs = idleThreshold + 17L, inputIdleGapMs = now - (mark - arrivalBeforeMark),
                inputIdleThresholdMs = idleThreshold, keyframeDecodedSinceStart = true, sessionHasRendered = true,
                unansweredInputMs = tracker.waitedMs(now), unansweredFrames = tracker.frames(),
            )
            assertEquals("arrived $arrivalBeforeMark ms before the mark", Cause.AWAITING_OUTPUT, cause)
        }
    }

    @Test
    fun `a cable session, which passes neither figure, is judged exactly as before`() {
        // The decoder gives the two figures for wireless sessions only. Without them the new cause
        // is never the answer, in the very case it was made for and in every other.
        val asBefore = DecoderStallCausePolicy.classify(
            stallGapMs = 2017L, inputIdleGapMs = 12L, inputIdleThresholdMs = idleThreshold,
            keyframeDecodedSinceStart = true, sessionHasRendered = true,
        )
        assertEquals(Cause.STALLED, asBefore)
        for (stallGap in listOf(2001L, 2017L, 5524L, 10_001L)) for (idle in listOf(0L, 12L, 1999L, 2001L, 30_000L))
            for (keyframe in listOf(true, false)) for (rendered in listOf(true, false)) {
                val cause = DecoderStallCausePolicy.classify(stallGap, idle, idleThreshold, keyframe, rendered)
                assertTrue("gap=$stallGap idle=$idle keyframe=$keyframe rendered=$rendered", cause != Cause.AWAITING_OUTPUT)
            }
    }
}
