package com.andrerinas.openheadunit.aap

import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog

/**
 * One "Session summary" line per Android Auto session: the route, how far it got, what video and
 * car sensors it asked for, and why it ended.
 *
 * Added after BLYD 1.0.4 on a Seal 6, where every wireless session ended seconds after the phone
 * connected and the QR report, which keeps only a few lines, showed that the phone connected but
 * not why it left. The QR report keeps this line (IssueLinkBuilder.KEY_LOG_MARKERS).
 *
 * Safe from any thread. The first cause noted wins: the phone's goodbye is what ends the read loop,
 * and the read loop's own "closed" that follows it is not the reason.
 */
object SessionTrace {
    private val lock = Any()
    private var open = false
    private var startedAt = 0L
    private var route = ""
    private var reached = "connected"
    private var video: String? = null
    private var carSensors: String? = null
    private var cause: String? = null

    /** A session's link is up (TCP accepted, or USB opened). */
    fun begin(route: String) = synchronized(lock) {
        open = true
        startedAt = SystemClock.elapsedRealtime()
        this.route = route
        reached = "connected"
        video = null
        carSensors = null
        cause = null
    }

    /** How far the session got, in order: "secure link", "service discovery", "video started". */
    fun reached(stage: String) = synchronized(lock) { if (open) reached = stage }

    /** What service discovery asked the phone for, e.g. "H.264 1280x720 30 fps". */
    fun video(description: String) = synchronized(lock) { if (open) video = description }

    /** The car sensors announced to the phone, empty for none. */
    fun carSensors(names: List<String>) = synchronized(lock) {
        if (open) carSensors = names.ifEmpty { listOf("none") }.joinToString("+")
    }

    /** Why it is ending. Only the first call counts. */
    fun ended(why: String) = synchronized(lock) { if (open && cause == null) cause = why }

    /** Logs the summary once, when the session's teardown runs. */
    fun finish(framesShown: Long) {
        val line = synchronized(lock) {
            if (!open) return
            open = false
            summary(
                route = route,
                seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000,
                reached = if (framesShown > 0) "video shown" else reached,
                video = video,
                carSensors = carSensors,
                cause = cause,
                framesShown = framesShown,
            )
        }
        if (framesShown > 0) AppLog.i(line) else AppLog.w(line)
    }

    /** Pure, so it is unit-tested. */
    fun summary(
        route: String,
        seconds: Long,
        reached: String,
        video: String?,
        carSensors: String?,
        cause: String?,
        framesShown: Long,
    ): String = // The cause first: the QR report cuts long lines from the end.
        "Session summary: ended by ${cause ?: "unknown"} after ${seconds}s; $route; got to $reached; " +
            "video ${video ?: "not asked"}; car sensors ${carSensors ?: "not asked"}; frames $framesShown."
}
