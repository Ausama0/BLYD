package com.andrerinas.openheadunit.aap

/**
 * How fast the Bluetooth half of a wireless connection is walked through.
 *
 * Two waits sit in that half, both older than BLYD and both guesses: 2 s before the first wake
 * poke ("small safety delay") and 1 s between the phone asking for the Wi-Fi details and their
 * being sent ("give the phone more processing time"). On a Seal 6 over the app hotspot (BLYD 1.0.5)
 * the whole connection took 10.2 s from starting the hotspot to the first picture, and these two
 * waits were 3.0 s of it. The reference implementations that the wake loop's cadence is taken from
 * send the details as soon as they are asked for.
 *
 * The app hotspot gets the [QUICK] pace: its network exists before the phone is woken and nothing
 * else on the radio is being set up at that moment. Every other route keeps [STEADY] exactly as it
 * was.
 *
 * The quick pace takes itself back, and it is judged by the one comparison that says something
 * about it. After a quick attempt that handed the details over and got no session, the next attempt
 * is walked at the steady pace ([REST]). If that one lands within [REST_PROVES_WITHIN_MS], the
 * route works and the quick pace is what failed: a strike. If it gets no session either, the pace
 * was not the reason (a phone with its Wi-Fi off, say): nothing is held against the quick pace, and
 * the route stays steady until a session lands. Until the quick pace has landed once on this car
 * one strike is enough; after that it takes two with no quick landing between them. The route then
 * keeps [STEADY] for [STEADY_FOR_MS], tries the quick pace once more, and keeps [STEADY] for
 * [LONG_STEADY_FOR_MS] each time that try strikes again.
 *
 * A quick retry in place of the steady one would not do. A quick pace that fails only the first
 * attempt of a connection would see its retry land and its count cleared, every time, and every
 * connection would go on paying for one failed attempt.
 */
object HandoffPace {
    data class Pace(val firstWakeDelayMs: Long, val detailsDelayMs: Long, val quick: Boolean, val rest: Boolean = false) {
        /** For the log and the report. */
        val label: String
            get() = when {
                quick -> "quick"
                rest -> "steady, after a quick miss"
                else -> "steady"
            }
    }

    /** The pace every route had up to BLYD 1.0.6. */
    val STEADY = Pace(firstWakeDelayMs = 2_000L, detailsDelayMs = 1_000L, quick = false)

    /**
     * Long enough for the hotspot's first beacons and for a burst of credential deliveries to
     * collapse into one wake, short enough to give back 2.7 s.
     */
    val QUICK = Pace(firstWakeDelayMs = 150L, detailsDelayMs = 100L, quick = true)

    /** The steady pace for the one attempt after a quick miss: how it ends is what judges the quick pace. */
    val REST = STEADY.copy(rest = true)

    /**
     * What the app hotspot has learned about the quick pace (Settings keeps it).
     *
     * [strikes] are quick misses that the steady pace made good straight after, counted since the
     * quick pace last landed; [lastStrikeAtMs] is when the last of them was. [restingSinceMs] is
     * when the last quick attempt missed, [STEADY_MISSED_TOO] once a steady attempt has missed after
     * it, and 0 once a session has landed. [proven] says the quick pace has landed on this car at
     * least once.
     */
    data class Learned(
        val strikes: Int = 0,
        val lastStrikeAtMs: Long = 0L,
        val restingSinceMs: Long = 0L,
        val proven: Boolean = false,
    )

    /** Strikes that set the quick pace aside on a car where it has never landed. */
    const val STRIKES_UNPROVEN = 1

    /** The same on a car where it has: one could be anything, two with no landing between are not. */
    const val STRIKES_PROVEN = 2

    /** How long the steady pace is kept before the quick one gets another try: 7 days. */
    const val STEADY_FOR_MS = 7L * 24 * 60 * 60 * 1000

    /** The same after that try struck again: 30 days, as for a picture the phone refused. */
    const val LONG_STEADY_FOR_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * How soon after a quick miss the steady attempt has to land to count against the quick pace.
     * The car retries within a minute; a landing much later was made under other conditions (the
     * next drive, a phone that had been left behind) and proves nothing.
     */
    const val REST_PROVES_WITHIN_MS = 5L * 60 * 1000

    /**
     * [Learned.restingSinceMs] after the steady stand-in got no session either: still steady, but
     * whatever lands now proves nothing about the quick pace.
     */
    const val STEADY_MISSED_TOO = 1L

    private const val MAX_STRIKES = 99

    fun strikesAllowed(proven: Boolean): Int = if (proven) STRIKES_PROVEN else STRIKES_UNPROVEN

    /** How long the steady pace is kept at this count, 0 while the quick pace is still allowed. */
    fun steadyForMs(learned: Learned): Long {
        val limit = strikesAllowed(learned.proven)
        return when {
            learned.strikes < limit -> 0L
            learned.strikes == limit -> STEADY_FOR_MS
            else -> LONG_STEADY_FOR_MS
        }
    }

    /** A clock that went backwards keeps the steady pace rather than forget the strikes. */
    fun choose(appHotspot: Boolean, boost: Boolean, learned: Learned, nowMs: Long): Pace {
        if (!appHotspot || !boost) return STEADY
        if (learned.restingSinceMs != 0L) return REST
        val keep = steadyForMs(learned)
        return if (keep > 0L && nowMs - learned.lastStrikeAtMs < keep) STEADY else QUICK
    }

    /**
     * The pause before the Wi-Fi details go out.
     *
     * A phone that is still on the network from an earlier session does not wait for the details:
     * it opens its session right after WifiStartRequest. Details that follow it make it join again
     * and open a second session that replaces the first, and the car then reconnects in a loop
     * (Open Headunit a0117bbe; that phone's session landed 1.0 s into the pause). The pause is what
     * lets that session be seen first, so the quick one is only for a network whose details have
     * never been handed over, which no phone can be on yet. After that it is the full steady pause,
     * whatever the pace.
     */
    fun detailsDelayMs(pace: Pace, networkHandedOverBefore: Boolean): Long =
        if (networkHandedOverBefore) maxOf(pace.detailsDelayMs, STEADY.detailsDelayMs) else pace.detailsDelayMs

    /**
     * What is known after one attempt, or null when the attempt says nothing about the pace: the
     * Wi-Fi details never went out, or it was a steady attempt that was not standing in for a
     * quick one. [landed] is the projection session arriving over Wi-Fi.
     */
    fun after(pace: Pace, detailsSent: Boolean, landed: Boolean, learned: Learned, nowMs: Long): Learned? = when {
        !detailsSent -> null
        pace.quick && landed -> learned.copy(strikes = 0, restingSinceMs = 0L, proven = true)
        pace.quick -> learned.copy(restingSinceMs = nowMs)
        !pace.rest -> null
        !landed -> learned.copy(restingSinceMs = STEADY_MISSED_TOO)
        learned.restingSinceMs != 0L && learned.restingSinceMs != STEADY_MISSED_TOO &&
            nowMs - learned.restingSinceMs in 0..REST_PROVES_WITHIN_MS ->
            learned.copy(strikes = minOf(learned.strikes + 1, MAX_STRIKES), lastStrikeAtMs = nowMs, restingSinceMs = 0L)
        else -> learned.copy(restingSinceMs = 0L)
    }

    /**
     * Whether a wake the user or the home screen asked for would cut into a connection that is
     * already under way. A wake cancels the one before it, which closes the hands-free link the
     * phone is watching, and opens a new one on the radio the phone is joining the Wi-Fi with. On
     * the Seal 6 report that happened 0.3 s after the Wi-Fi details went out, and the new link then
     * stayed open for 20 s of the stream.
     *
     * Only a young attempt is protected, so Connect still works as the way out of a stuck one:
     * [handshakeAgeMs] is how long ago the phone opened the Android Auto channel and
     * [sinceDetailsMs] how long ago the Wi-Fi details went out, each null when it has not happened.
     */
    fun wakeWouldInterrupt(sessionUp: Boolean, handshakeAgeMs: Long?, sinceDetailsMs: Long?): Boolean =
        sessionUp ||
            (handshakeAgeMs != null && handshakeAgeMs in 0 until YOUNG_HANDSHAKE_MS) ||
            (sinceDetailsMs != null && sinceDetailsMs in 0 until YOUNG_JOIN_MS)

    /** The exchange takes about 1.5 s; a phone that has said nothing for this long is stuck. */
    const val YOUNG_HANDSHAKE_MS = 10_000L

    /** The slowest good join on file took 3.3 s; past this the phone is not coming by itself. */
    const val YOUNG_JOIN_MS = 12_000L
}
