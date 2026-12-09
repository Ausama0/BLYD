package com.andrerinas.openheadunit.aap

import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog

/**
 * One "Session summary" line per Android Auto session: the route, how far it got, what video and
 * car sensors it asked for, and why it ended.
 *
 * Added after BLYD 1.0.4 on a Seal 6, where every wireless session ended seconds after the phone
 * connected and the QR report, which keeps only a few lines, showed that the phone connected but
 * not why it left. The QR report keeps this line (IssueLinkBuilder.KEY_LOG_MARKERS). It also feeds
 * [WirelessVideoFallback], which reads a quick hang-up as the phone refusing the picture asked for.
 *
 * Safe from any thread. The first cause noted wins: the phone's goodbye is what ends the read loop,
 * and the read loop's own "closed" that follows it is not the reason.
 */
object SessionTrace {
    private val lock = Any()
    private var open = false
    private var startedAt = 0L
    private var route = ""
    private var wireless = false
    private var reached = "connected"
    private var reachedDiscovery = false
    private var video: String? = null
    private var askedAboveCap = false
    private var fallbackRoute: String? = null
    private var cappedByFallback = false
    private var carSensors: String? = null
    private var cause: String? = null
    private var phoneEnded = false
    private var videoBase: String? = null
    private var offeredRates: List<Int> = emptyList()
    private var appHotspotOffer = false
    private var chosenIndex: Int? = null

    /**
     * The lateness of this session's main-screen frames ([LinkLateness]), from its first frame to
     * its last. Fed by AapVideo, read by the decoder's throughput line and by the summary.
     */
    @Volatile var link: LinkLateness? = null
        private set

    /**
     * How late the phone's pings arrive this session: the same link with no encoder in front of
     * it, which is what tells a slow link from frames the phone made late. Fed by the control
     * channel, read by the summary.
     */
    @Volatile var pings: PingLateness? = null
        private set

    /**
     * Whether the session that is up came over Wi-Fi rather than the cable. The cable's sessions
     * are left exactly as they were (the owner's instruction of 2026-12-04), so a change to
     * something both kinds share, such as the decoder's watchdog, asks this first.
     */
    val wirelessSession: Boolean get() = synchronized(lock) { open && wireless }

    /** A session's link is up (TCP accepted, or USB opened). */
    fun begin(route: String, wireless: Boolean) = synchronized(lock) {
        open = true
        startedAt = SystemClock.elapsedRealtime()
        this.route = route
        this.wireless = wireless
        reached = "connected"
        reachedDiscovery = false
        video = null
        askedAboveCap = false
        fallbackRoute = null
        cappedByFallback = false
        carSensors = null
        cause = null
        phoneEnded = false
        videoBase = null
        offeredRates = emptyList()
        appHotspotOffer = false
        chosenIndex = null
        link = LinkLateness()
        pings = PingLateness()
    }

    /** How far the session got, in order: "secure link", "service discovery". */
    fun reached(stage: String) = synchronized(lock) {
        if (!open) return
        reached = stage
        if (stage == "service discovery") reachedDiscovery = true
    }

    /**
     * What service discovery asked the phone for. [fallbackRoute] is the name the route is tracked
     * under by [WirelessVideoFallback] (null for USB and the app hotspot), and [cappedByFallback]
     * says the smaller picture was asked for because of an earlier refusal, not because of the band.
     */
    fun video(
        hevc: Boolean, width: Int, height: Int, fps: Int,
        fallbackRoute: String? = null, cappedByFallback: Boolean = false,
        frameRates: List<Int> = listOf(fps), appHotspot: Boolean = false,
    ) = synchronized(lock) {
        if (!open) return
        videoBase = "${if (hevc) "H.265" else "H.264"} ${width}x$height"
        offeredRates = frameRates
        appHotspotOffer = appHotspot
        chosenIndex = null
        video = describeVideo(videoBase!!, frameRates, null)
        askedAboveCap = asksAboveProven(hevc, width, height, frameRates.maxOrNull() ?: fps)
        this.fallbackRoute = fallbackRoute
        this.cappedByFallback = cappedByFallback
    }

    /** The phone started video with the offer at [index] (Media Start on the main screen). */
    fun videoChosen(index: Int) = synchronized(lock) {
        if (!open) return
        val base = videoBase ?: return
        chosenIndex = index
        video = describeVideo(base, offeredRates, index)
    }

    /** How many pictures the phone was offered on the main screen; AapControl lists that many. */
    fun offeredVideoConfigs(): Int = synchronized(lock) { if (open) offeredRates.size.coerceAtLeast(1) else 1 }

    /** The frame rate the phone started, or null before it has. */
    fun chosenFrameRate(): Int? = synchronized(lock) { chosenIndex?.let { offeredRates.getOrNull(it) } }

    /**
     * Pure. One offer reads as it always did ("H.264 1280x720 30 fps"); several name what the phone
     * took once it has ("H.264 1280x720 60 fps (the phone's pick of 60/30)").
     */
    fun describeVideo(base: String, frameRates: List<Int>, chosenIndex: Int?): String {
        if (frameRates.size <= 1) return "$base ${frameRates.firstOrNull() ?: 0} fps"
        val offered = frameRates.joinToString("/")
        val chosen = chosenIndex?.let { frameRates.getOrNull(it) }
            ?: return "$base offered at $offered fps"
        return "$base $chosen fps (the phone's pick of $offered)"
    }

    /** Pure: more than the one picture that has held on a 2.4 GHz link (H.264, 720p, 30 fps). */
    fun asksAboveProven(hevc: Boolean, width: Int, height: Int, fps: Int): Boolean {
        val cap = LocalHotspotPolicy.CAPPED_RESOLUTION
        return hevc || width * height > cap.width * cap.height || fps > LocalHotspotPolicy.CAPPED_FRAME_RATE
    }

    /** The car sensors announced to the phone, empty for none. */
    fun carSensors(names: List<String>) = synchronized(lock) {
        if (open) carSensors = names.ifEmpty { listOf("none") }.joinToString("+")
    }

    /** Why it is ending. Only the first call counts; [byPhone] when the phone ended it. */
    fun ended(why: String, byPhone: Boolean = false) = synchronized(lock) {
        if (open && cause == null) {
            cause = why
            phoneEnded = byPhone
        }
    }

    /** Logs the summary once, when the session's teardown runs. */
    fun finish(framesShown: Long) {
        var refused = false
        var fallbackKey: String? = null
        var byFallback = false
        var hotspot = false
        var offeredFull = false
        var chosenFps: Int? = null
        var linkStats: LinkLateness.Stats? = null
        var pingStats: PingLateness.Stats? = null
        val line = synchronized(lock) {
            if (!open) return
            open = false
            fallbackKey = fallbackRoute
            byFallback = cappedByFallback
            hotspot = appHotspotOffer
            offeredFull = offeredRates.size > 1
            chosenFps = chosenIndex?.let { offeredRates.getOrNull(it) }
            linkStats = link?.session()
            pingStats = pings?.session()
            val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000
            refused = WirelessVideoFallback.isRefusal(
                wireless = wireless, askedAboveCap = askedAboveCap, reachedDiscovery = reachedDiscovery,
                phoneEnded = phoneEnded, seconds = seconds, framesShown = framesShown,
            )
            summary(
                route = route,
                seconds = seconds,
                reached = if (framesShown > 0) "video shown" else reached,
                video = video,
                carSensors = carSensors,
                cause = cause,
                framesShown = framesShown,
                link = linkStats?.let { LinkLateness.describe(it, seconds) }.orEmpty(),
                pings = pingStats?.let { PingLateness.describe(it) }.orEmpty(),
            )
        }
        if (framesShown > 0) AppLog.i(line) else AppLog.w(line)
        WirelessVideoFallback.sessionEnded(fallbackKey, refused, byFallback, framesShown)
        HotspotPicturePolicy.sessionEnded(hotspot, offeredFull, chosenFps, refused, framesShown, linkStats)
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
        link: String = "",
        pings: String = "",
    ): String = // The cause first: the QR report cuts long lines from the end.
        "Session summary: ended by ${cause ?: "unknown"} after ${seconds}s; $route; got to $reached; " +
            "video ${video ?: "not asked"}; car sensors ${carSensors ?: "not asked"}; frames $framesShown" +
            (if (link.isEmpty()) "" else "; $link") + (if (pings.isEmpty()) "" else "; $pings") + "."
}
