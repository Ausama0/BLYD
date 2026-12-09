package com.andrerinas.openheadunit.aap

/**
 * How late the phone's own pings arrive: the link's delay with the picture left out of it.
 *
 * The phone sends a ping about once a second, stamped with its own clock, down the same connection
 * as the video. [LinkLateness] measures the video frames against their stamps, and a frame can be
 * behind its stamp for two reasons that need opposite answers: the link kept it (a busy 2.4 GHz
 * channel, which a better network cures), or the phone made it late (an encoder that keeps a frame
 * until the next one while the screen stands still, which no network changes). A ping has no
 * encoder. Pings on time next to frames that are seconds behind is the phone; both behind is the
 * link. A car's report of 2026-12-08 could not say which: frames up to 4.8 s behind, on a link
 * that was never silent for 1.2 s.
 *
 * Measured like the frames: the smallest "arrived here minus stamped there" seen recently is the
 * link at its best, and a ping's lateness is how far its own difference is above that. Nothing
 * says what unit the stamp is in, so it is read off the first pings: microseconds and nanoseconds
 * are a thousand apart, and no delay is.
 *
 * Only reads what the phone sends anyway. One instance per session; written by the read thread,
 * read by the session summary.
 */
class PingLateness(private val windowMs: Long = 20_000L) {
    data class Stats(val pings: Int, val late: Int, val veryLate: Int, val worstMs: Long) {
        val latePercent: Int get() = if (pings > 0) late * 100 / pings else 0
    }

    private var seen = 0
    private var firstStamp = 0L
    private var firstArrivalMs = 0L
    private var lastStamp = Long.MIN_VALUE

    /** Stamp units in a millisecond: 0 until known, [UNREADABLE] when the stamps are no clock. */
    private var unitsPerMs = 0L

    private var bucketStartedAt = 0L
    private var bucketMin = Long.MAX_VALUE
    private var previousMin = Long.MAX_VALUE

    private var pings = 0
    private var late = 0
    private var veryLate = 0
    private var worst = 0L

    /**
     * A ping is here. [stamp] is the phone's timestamp as sent, [arrivalMs] this unit's monotonic
     * clock in milliseconds. Returns its lateness in ms, or -1 for a ping that is not measured
     * (the first ones, while the stamp's unit is being found).
     */
    @Synchronized
    fun onPing(stamp: Long, arrivalMs: Long): Long {
        if (seen++ == 0) {
            firstStamp = stamp
            firstArrivalMs = arrivalMs
            return -1L
        }
        if (unitsPerMs == UNREADABLE) return -1L
        if (unitsPerMs == 0L) {
            val elapsedMs = arrivalMs - firstArrivalMs
            if (elapsedMs < UNIT_SPAN_MS) return -1L
            unitsPerMs = unitsPerMs(stamp - firstStamp, elapsedMs)
            if (unitsPerMs == UNREADABLE) return -1L
        }
        // A stamp that runs backwards is another clock: the best case so far says nothing about it.
        if (lastStamp != Long.MIN_VALUE && stamp < lastStamp) {
            bucketMin = Long.MAX_VALUE
            previousMin = Long.MAX_VALUE
        }
        lastStamp = stamp

        val difference = arrivalMs - stamp / unitsPerMs
        if (bucketMin == Long.MAX_VALUE && previousMin == Long.MAX_VALUE) bucketStartedAt = arrivalMs
        if (arrivalMs - bucketStartedAt >= windowMs) {
            previousMin = bucketMin
            bucketMin = Long.MAX_VALUE
            bucketStartedAt = arrivalMs
        }
        if (difference < bucketMin) bucketMin = difference
        val lateness = difference - minOf(bucketMin, previousMin)

        pings++
        if (lateness > LinkLateness.LATE_MS) late++
        if (lateness > LinkLateness.VERY_LATE_MS) veryLate++
        if (lateness > worst) worst = lateness
        return lateness
    }

    @Synchronized
    fun session(): Stats = Stats(pings, late, veryLate, worst)

    companion object {
        /** The first and the deciding ping are at least this far apart, so a late one cannot mislead. */
        const val UNIT_SPAN_MS = 2_000L

        const val UNREADABLE = -1L

        /**
         * The stamp's unit from how far the stamps moved in [elapsedMs]: nanoseconds, microseconds
         * or milliseconds, each a thousand from the next, so a ping that came seconds late still
         * lands on the right one. Stamps that did not move with the clock give [UNREADABLE]. Pure.
         */
        fun unitsPerMs(stamped: Long, elapsedMs: Long): Long {
            if (elapsedMs <= 0L || stamped <= 0L) return UNREADABLE
            val perMs = stamped.toDouble() / elapsedMs
            return when {
                perMs >= 31_623.0 && perMs < 31_623_000.0 -> 1_000_000L
                perMs >= 31.6 && perMs < 31_623.0 -> 1_000L
                perMs >= 0.0316 && perMs < 31.6 -> 1L
                else -> UNREADABLE
            }
        }

        /** For the session summary; empty when no ping was measured. */
        fun describe(stats: Stats): String =
            if (stats.pings == 0) ""
            else "phone pings ${stats.pings}, late ${stats.latePercent}% " +
                "(over ${LinkLateness.VERY_LATE_MS}ms: ${stats.veryLate}), worst ${stats.worstMs}ms"
    }
}
