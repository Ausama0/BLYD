package com.andrerinas.openheadunit.decoder

/**
 * Separates a decoder that is broken from one that has simply not been given a keyframe yet.
 *
 * The output-side watchdog fires on "input is arriving and nothing is coming out", and its only
 * answer is to rebuild the MediaCodec. That answer is wrong for one common case, and wrong in a way
 * that feeds itself.
 *
 * A codec rebuilt mid-session resumes on whatever access unit arrives next, which is almost always a
 * P-frame. It cannot produce a picture from that, and it will not produce one until an IDR arrives.
 * Android Auto sends those on a fixed ~69s cadence that `VideoConfiguration` gives us no way to
 * shorten, and the protocol has no keyframe-request message at all - the release/regain focus cycle
 * is the only lever that exists. So the decoder is silent for up to a full GOP through no fault of
 * its own, the watchdog reads that silence as a fault, rebuilds again, and the rebuild resets the
 * wait. Each pass also runs the transport's decoder-error path, which used to cancel the very clock
 * that would have escalated to the cycle.
 *
 * Measured on a UNISOC MT50 under injected mid-stream corruption: four rebuilds in 33s, the restart
 * budget gone, then stalls at 10, 20, 30, 40, 50 and 60 seconds with `rendered=0` throughout while
 * input flowed at ~50fps. Android Auto's own client eventually asked whether its screen was visible.
 *
 * ### A keyframe that decodes, not one that was fed
 *
 * [keyframeDecodedSinceStart] is measured at the codec's output for a reason. An access unit that
 * lost a fragment in the middle still carries its parameter sets and IDR slice at the head, so it
 * scans as a keyframe, is fed like one, and produces no picture. Counting that as "the codec has had
 * what it needs" put this straight back on the rebuild path - and at one middle fragment lost in
 * three, a later round measured the whole pre-fix signature returning: two exhausted restart ladders
 * and 90+ seconds of `rendered=0`. See [KeyframeRepairTracker].
 *
 * Naming the starved case costs nothing on the healthy path and turns the loop into a wait.
 *
 * Pure: no clock, no logging. The caller supplies the elapsed times it already has.
 */
object DecoderStallCausePolicy {

    /**
     * How long a keyframe-starved decoder is left alone before the ordinary rebuild path resumes.
     *
     * A bound rather than an open wait, because "no keyframe has reached the codec" is also what a
     * decoder looks like when the fault is somewhere this cannot see. Everything meant to resolve the
     * starvation is far quicker than this: the escalated focus cycle produces a keyframe 0.52-0.78s
     * after the release, and the warm-relaunch path escalates after 850ms. Fifteen seconds is well
     * clear of both and well short of the ~69s GOP, so a decoder that is genuinely dead still reaches
     * the rebuild - and the codec-type fallback behind it - inside the same session.
     */
    const val KEYFRAME_STARVATION_PATIENCE_MS = 15_000L

    /**
     * Pictures that must be waiting on the codec before its silence can be a stall: one a decoder
     * may hold back until the next arrives, the one that has only just arrived, and one more. A
     * stream that is moving reaches it in a tenth of a second.
     */
    const val MIN_UNANSWERED_FRAMES = 3

    enum class Cause {
        /** The phone has stopped sending. Not a decoder fault and never was; the caller stays silent. */
        PHONE_IDLE,

        /**
         * The picture stood still and has only just moved again: the frames that ended the pause
         * have not had the time a decoder needs. Not a fault; the caller looks again on its next pass.
         */
        AWAITING_OUTPUT,

        /**
         * Input is arriving, but no keyframe has decoded on this codec since it started, so there
         * is nothing it could have rendered. Ask for a keyframe; do not rebuild.
         */
        STARVED_OF_KEYFRAME,

        /** Input is arriving, the codec has had what it needs, and nothing is coming out. */
        STALLED,
    }

    /**
     * @param stallGapMs time since the last rendered frame, or since this codec started if none.
     * @param inputIdleGapMs time since the last bytes arrived from the phone.
     * @param inputIdleThresholdMs how long that gap has to be before the phone counts as idle.
     * @param keyframeDecodedSinceStart whether a keyframe has produced output on this codec
     *   instance. Not whether one was fed - a holed keyframe is fed and decodes to nothing.
     * @param sessionHasRendered whether any frame at all has rendered this session. A cold start that
     *   has never rendered stays on the ordinary path deliberately: there the codec type is still
     *   unproven, and the rebuild is what reaches the one-time fallback to the other codec.
     * @param unansweredInputMs how long ago the first picture went into the codec that it has not
     *   answered with any output ([UnansweredInput]).
     * @param unansweredFrames how many pictures are waiting like that. The defaults of both are
     *   "long ago" and "many", which is the rule as it was.
     *
     * ### Why the last two exist
     *
     * [stallGapMs] counts from the last picture, so on a screen that stood still it is long before
     * any frame is owed. The caller restarts that clock every [inputIdleThresholdMs] while the phone
     * is idle, which leaves a moment at the end of each such stretch where "no output for two
     * seconds" and "input arrived just now" are both true of a decoder with nothing wrong: a frame
     * that lands a few milliseconds before the clock runs out, or a unit a codec never answers
     * (parameter sets on their own). That was read as a stall and the codec was rebuilt, which
     * costs the picture until the phone sends a keyframe. A car's report of 2026-12-08 has a
     * rebuild 17 ms past the mark on a decoder that showed every other frame within 94 ms of its
     * arrival, and the picture stayed broken for 5.5 s.
     *
     * A stall is pictures going unanswered for the whole threshold, so that is what is asked now.
     * The count is there for a decoder that keeps one frame back until the next arrives: after a
     * still screen its oldest unanswered picture is as old as the pause, and the picture that ends
     * the pause makes two. [MIN_UNANSWERED_FRAMES] is one more than that.
     */
    fun classify(
        stallGapMs: Long,
        inputIdleGapMs: Long,
        inputIdleThresholdMs: Long,
        keyframeDecodedSinceStart: Boolean,
        sessionHasRendered: Boolean,
        unansweredInputMs: Long = Long.MAX_VALUE,
        unansweredFrames: Int = Int.MAX_VALUE,
    ): Cause {
        if (inputIdleGapMs > inputIdleThresholdMs) return Cause.PHONE_IDLE
        if (unansweredInputMs < inputIdleThresholdMs || unansweredFrames < MIN_UNANSWERED_FRAMES) {
            return Cause.AWAITING_OUTPUT
        }
        if (keyframeDecodedSinceStart) return Cause.STALLED
        if (!sessionHasRendered) return Cause.STALLED
        if (stallGapMs >= KEYFRAME_STARVATION_PATIENCE_MS) return Cause.STALLED
        return Cause.STARVED_OF_KEYFRAME
    }
}
