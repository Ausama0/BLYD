package com.andrerinas.openheadunit.aap

/**
 * How late the main screen's video frames arrive, and how much the link is carrying.
 *
 * Every frame carries the phone's own timestamp. The two clocks share no zero, so the smallest
 * difference "arrived here minus stamped there" seen recently is taken as the link at its best, and
 * each frame's lateness is how far its own difference is above that. A wired link sits within a
 * few milliseconds; a busy 2.4 GHz channel shows frames 100 ms and more behind, which is what the
 * eye reads as lag, and until BLYD 1.0.7 no line in a report said so: "fed" counts frames, and a
 * frame that came 300 ms late counts like any other.
 *
 * The best case is a sliding minimum over two [windowMs] buckets, so a slow drift between the two
 * clocks is followed and one early frame is not held against the next hour.
 *
 * One instance per session, for the main screen only. Written by the read thread, read by the
 * decoder's output thread and by the session summary.
 */
class LinkLateness(private val windowMs: Long = 20_000L) {
    /** One reporting interval, or a whole session. */
    data class Stats(
        val frames: Int,
        val late: Int,
        val veryLate: Int,
        val worstMs: Long,
        val totalLateMs: Long,
        val bytes: Long,
    ) {
        val meanMs: Long get() = if (frames > 0) totalLateMs / frames else 0L

        /** Share of frames more than [LATE_MS] behind, in percent. */
        val latePercent: Int get() = if (frames > 0) late * 100 / frames else 0

        /** Share of frames more than [VERY_LATE_MS] behind, in percent. */
        val veryLatePercent: Int get() = if (frames > 0) veryLate * 100 / frames else 0

        fun kbps(elapsedMs: Long): Long = if (elapsedMs > 0) bytes * 8 / elapsedMs else 0L
    }

    private var bucketStartedAt = 0L
    private var bucketMin = Long.MAX_VALUE
    private var previousMin = Long.MAX_VALUE
    private var lastStampUs = Long.MIN_VALUE

    /**
     * The phone's own frame interval in microseconds, smoothed over its last few frames; 0 until
     * two frames have come. Read by the decoder's output thread to choose how it paces
     * (DirectPathPacer), which is why it is volatile rather than under the lock.
     */
    @Volatile var sourceIntervalUs: Long = 0L
        private set

    private var frames = 0
    private var late = 0
    private var veryLate = 0
    private var worst = 0L
    private var total = 0L
    private var bytes = 0L

    private var sFrames = 0
    private var sLate = 0
    private var sVeryLate = 0
    private var sWorst = 0L
    private var sTotal = 0L
    private var sBytes = 0L

    /**
     * A whole frame is here. [stampUs] is the phone's timestamp in microseconds, [arrivalMs] this
     * unit's monotonic clock in milliseconds, [size] the frame's bytes. Returns its lateness in ms.
     */
    @Synchronized
    fun onFrame(stampUs: Long, arrivalMs: Long, size: Int): Long {
        // A stamp that runs backwards by more than a moment is another stream (the phone restarted
        // its encoder): what was the best case before says nothing about it.
        if (lastStampUs != Long.MIN_VALUE && stampUs < lastStampUs - RESTART_BACKSTEP_US) {
            bucketMin = Long.MAX_VALUE
            previousMin = Long.MAX_VALUE
            bucketStartedAt = arrivalMs
        }
        // How fast the phone is making frames, by its own stamps: the link can bunch frames up but
        // cannot change these. A pause counts as a long step, not as its whole length.
        if (lastStampUs != Long.MIN_VALUE && stampUs > lastStampUs) {
            val step = minOf(stampUs - lastStampUs, SOURCE_STEP_CAP_US)
            sourceIntervalUs = if (sourceIntervalUs == 0L) step else (sourceIntervalUs * 7 + step) / 8
        }
        lastStampUs = stampUs

        val difference = arrivalMs - stampUs / 1000
        if (bucketMin == Long.MAX_VALUE && previousMin == Long.MAX_VALUE) bucketStartedAt = arrivalMs
        if (arrivalMs - bucketStartedAt >= windowMs) {
            previousMin = bucketMin
            bucketMin = Long.MAX_VALUE
            bucketStartedAt = arrivalMs
        }
        if (difference < bucketMin) bucketMin = difference
        val best = minOf(bucketMin, previousMin)
        val lateness = difference - best

        frames++; sFrames++
        total += lateness; sTotal += lateness
        bytes += size; sBytes += size
        if (lateness > LATE_MS) { late++; sLate++ }
        if (lateness > VERY_LATE_MS) { veryLate++; sVeryLate++ }
        if (lateness > worst) worst = lateness
        if (lateness > sWorst) sWorst = lateness
        return lateness
    }

    /** What happened since the last call, for the decoder's throughput line. Starts a new interval. */
    @Synchronized
    fun takeInterval(): Stats {
        val out = Stats(frames, late, veryLate, worst, total, bytes)
        frames = 0; late = 0; veryLate = 0; worst = 0L; total = 0L; bytes = 0L
        return out
    }

    @Synchronized
    fun session(): Stats = Stats(sFrames, sLate, sVeryLate, sWorst, sTotal, sBytes)

    companion object {
        /** A frame this far behind the link's best is one the eye can catch: three frames at 30 fps. */
        const val LATE_MS = 100L

        /** And this far behind is lag anybody would name. */
        const val VERY_LATE_MS = 250L

        private const val RESTART_BACKSTEP_US = 2_000_000L

        /** A step longer than this is a pause in the picture, and counts as this much. */
        const val SOURCE_STEP_CAP_US = 50_000L

        /** Frames a session must have carried before its numbers say anything about the link. */
        const val MIN_FRAMES_TO_JUDGE = 1_800

        /**
         * Whether a session's link was too slow for what it carried: more than [TOO_LATE_PERCENT]
         * of its frames over [LATE_MS] behind. Pure, so it is unit-tested.
         *
         * Frames that are seconds behind are deliberately not held against the link on their own.
         * The first car's sessions (2026-12-08) had 4 to 7% of their frames over [VERY_LATE_MS]
         * behind, the worst 4.8 s, on a link that was never silent for 1.2 s: a frame the phone
         * itself kept back across a still screen reads the same here as one the link kept back.
         * [PingLateness] is what tells the two apart.
         */
        fun tooSlow(stats: Stats): Boolean =
            stats.frames >= MIN_FRAMES_TO_JUDGE && stats.latePercent > TOO_LATE_PERCENT

        const val TOO_LATE_PERCENT = 15

        /** For the session summary; empty when there was no video to measure. */
        fun describe(stats: Stats, seconds: Long): String =
            if (stats.frames == 0) "" else
                "link ${stats.kbps(seconds * 1000)} kbit/s, frames late ${stats.latePercent}% " +
                    "(over ${VERY_LATE_MS}ms: ${stats.veryLatePercent}%), " +
                    "mean ${stats.meanMs}ms, worst ${stats.worstMs}ms"
    }
}
