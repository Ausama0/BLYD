package com.andrerinas.openheadunit.decoder

/**
 * Gets every frame of the app hotspot's direct display path onto its own display refresh.
 *
 * [FrameReleasePacer] spaces frames with timestamps: both frames of a pair go to the compositor
 * at once, stamped "now" and "now + one refresh". That is exact while the picture runs at the
 * panel's rate, because a frame's stamp is then ahead of the moment the compositor is composing
 * for. With a 30 fps picture on a 60 Hz panel it is not: the pair arrives after a gap, the
 * compositor is already composing for a moment later than both stamps, finds both due, shows the
 * second and drops the first. Measured on the API 36 emulator with a 30 fps picture delivered in
 * pairs, which is how a busy 2.4 GHz link delivers it: 309 frames shown and 229 dropped in 18 s -
 * 17 fps on the glass out of 30.
 *
 * Keeping the second frame back in this app until one refresh has passed cures that (540 shown,
 * none dropped), and costs nothing at 30 fps, where every frame has two refreshes to itself. At
 * 60 fps it is the worse of the two: a wake-up that is half a millisecond off puts two frames
 * into one of the compositor's turns (70 dropped of 957, against 1 of 1077 with the stamps).
 *
 * So the method follows the picture. While the phone makes frames well slower than the panel
 * refreshes (the [sparse] case, which is any 30 fps picture on a 60 Hz panel), a frame that
 * comes too soon after another is held back here. While it makes them at about the panel's rate,
 * frames are stamped exactly as [FrameReleasePacer] stamps them.
 *
 * Only the app hotspot's direct path uses this (BLYD 1.0.7); a stored SurfaceView choice, and with
 * it the cable, keeps [FrameReleasePacer]. Output thread only.
 */
internal class DirectPathPacer(refreshRate: Float) {
    enum class How {
        /** Nothing is in its way: to the compositor now. */
        AT_ONCE,

        /** Kept back in this app until [Plan.targetNs], then to the compositor. */
        HOLD,

        /** To the compositor now, stamped to be shown at [Plan.targetNs]. */
        STAMP,

        /** Two refreshes of work are already stamped ahead: not shown. */
        SKIP,
    }

    data class Plan(val how: How, val targetNs: Long)

    val intervalNs: Long =
        (1_000_000_000.0 / (refreshRate.takeIf { it.isFinite() && it >= 24f && it <= 240f } ?: 60f)).toLong()

    private var started = false
    private var anchorNs = 0L

    /**
     * Whether the phone is making frames slowly enough for each to have more than a refresh to
     * itself. [sourceIntervalNs] is its own frame interval (LinkLateness.sourceIntervalUs); 0 is
     * "not known yet" and is taken as sparse, the method that cannot lose a frame of a pair.
     */
    fun sparse(sourceIntervalNs: Long): Boolean =
        sourceIntervalNs <= 0L || sourceIntervalNs * 10 >= intervalNs * SPARSE_FROM_TENTHS

    /** What to do with the frame that is ready at [nowNs]. Follow it with [released] unless it is a skip. */
    fun plan(nowNs: Long, sourceIntervalNs: Long): Plan {
        if (!started) return Plan(How.AT_ONCE, nowNs)
        if (sparse(sourceIntervalNs)) {
            // A little more than one refresh after the frame before: the compositor's cycle is
            // not known here, and exactly one refresh puts two frames into one of its turns as
            // soon as a wake-up is a little off (measured: about one frame lost per burst). A
            // sparse picture has the time to spare, so the little extra never adds up.
            val earliest = anchorNs + intervalNs + MARGIN_NS
            return if (earliest > nowNs) Plan(How.HOLD, earliest) else Plan(How.AT_ONCE, nowNs)
        }
        val target = maxOf(nowNs, anchorNs + intervalNs)
        return when {
            target - nowNs > intervalNs * 2 -> Plan(How.SKIP, target)
            target > nowNs -> Plan(How.STAMP, target)
            else -> Plan(How.AT_ONCE, nowNs)
        }
    }

    /**
     * The frame of [plan] went to the compositor at [atNs]. A held frame is counted from where it
     * was meant to go, so the few hundred microseconds a wake-up comes late do not add up through
     * a burst; a wake-up that came really late moves the count with it, so two frames still never
     * follow each other inside one refresh.
     */
    fun released(plan: Plan, atNs: Long) {
        started = true
        anchorNs = if (plan.how == How.STAMP) plan.targetNs else maxOf(plan.targetNs, atNs - LATE_WAKE_NS)
    }

    companion object {
        /**
         * Covers the way from this call to the compositor (three process hops), which is not the
         * same length twice, and a wake-up that is late. A frame that slips a refresh because of
         * it costs nothing: at 30 fps it then gets the two refreshes it was meant to have.
         */
        const val MARGIN_NS = 2_000_000L

        /** A wake-up later than this is taken as the moment the frame really went. */
        const val LATE_WAKE_NS = 1_000_000L

        /**
         * Sparse from 1.4 refreshes per frame: under about 43 fps on a 60 Hz panel. A 30 fps
         * picture is 2.0, a 60 fps one 1.0.
         */
        const val SPARSE_FROM_TENTHS = 14

        /**
         * Frames of one burst that are shown on a sparse picture; older ones are passed over. A
         * link that was silent for 120 ms hands a 30 fps picture four frames at once. Shown one
         * per refresh they take 50 ms, and since new frames come only every second refresh the
         * picture is level again a tenth of a second later, with no frame of the movement missing.
         * A longer silence is not replayed: its oldest frames go.
         */
        const val SPARSE_KEEP = 4
    }
}
