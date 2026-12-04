package com.andrerinas.openheadunit.aap

import android.content.Context
import android.content.SharedPreferences
import com.andrerinas.openheadunit.utils.AppLog

/**
 * The safety net behind the band caps: when the phone hangs up on a wireless session seconds after
 * service discovery, before a single frame, and the session had asked for more than H.264 at 720p
 * and 30 fps, the next sessions on that route ask for exactly that instead.
 *
 * That is how a phone refuses a picture it will not send over the link it has. On a Seal 6 it set
 * up every channel for 1080p/60 over 2.4 GHz Wi-Fi Direct (BLYD 1.0.5), and for 1080p H.265 over
 * the 2.4 GHz app hotspot (1.0.4), and closed the connection about 3 s later with no goodbye, while
 * H.264 at 720p and 30 fps held for a whole drive on the same band.
 *
 * A refusal caps its route for the rest of this run. When the smaller picture then shows on that
 * route, the pair (bigger refused, smaller worked) is kept for [KEEP_MS], so later drives start
 * with the picture that works instead of losing the first 15 s of each one. One hang-up alone is
 * never kept: a phone that also leaves the smaller picture is leaving for another reason.
 *
 * The app hotspot is never tracked here ([routeKey] is null for it): it has its own band rule.
 */
object WirelessVideoFallback {
    /** A session longer than this was not refused at the start. */
    const val QUICK_DROP_SECONDS = 15L

    /** Frames that say the smaller picture worked: about a second of video. */
    const val CONFIRM_FRAMES = 30L

    /** How long a confirmed refusal is remembered across restarts: 30 days. */
    const val KEEP_MS = 30L * 24 * 60 * 60 * 1000

    private const val PREFS = "video_fallback"

    private val lock = Any()
    private val refusedThisRun = HashSet<String>()
    @Volatile private var store: SharedPreferences? = null

    /** Safe to call often; the first call opens the small file the confirmations are kept in. */
    fun attach(context: Context) {
        if (store == null) store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /**
     * The name a session's route is tracked under, or null for one that never falls back: USB, and
     * the app hotspot. A Wi-Fi Direct group is tracked per band, because a refusal on one band
     * says nothing about the other.
     */
    fun routeKey(wireless: Boolean, nativeTransport: NativeTransport?, wifiDirectMhz: Int): String? = when {
        !wireless -> null
        nativeTransport == NativeTransport.LOCAL_HOTSPOT -> null
        nativeTransport == NativeTransport.WIFI_DIRECT -> if (wifiDirectMhz > 4000) "wifi_direct_5ghz" else "wifi_direct_2.4ghz"
        nativeTransport == NativeTransport.HOTSPOT -> "car_hotspot"
        else -> "wireless"
    }

    /** Why [route] is capped now, or null when it is not. */
    fun reason(route: String?, nowMs: Long = System.currentTimeMillis()): String? {
        if (route == null) return null
        if (synchronized(lock) { route in refusedThisRun }) return "The phone refused a bigger picture on this route earlier in this run"
        val keptAt = store?.getLong(route, 0L) ?: 0L
        return if (remembered(keptAt, nowMs)) "The phone refused a bigger picture on this route before, and the smaller one worked" else null
    }

    fun isActive(route: String?): Boolean = reason(route) != null

    /** Pure, so it is unit-tested. A clock that went backwards keeps the memory rather than drop it. */
    fun remembered(keptAtMs: Long, nowMs: Long): Boolean = keptAtMs > 0L && nowMs - keptAtMs < KEEP_MS

    /** Pure, so it is unit-tested. */
    fun isRefusal(
        wireless: Boolean,
        askedAboveCap: Boolean,
        reachedDiscovery: Boolean,
        phoneEnded: Boolean,
        seconds: Long,
        framesShown: Long,
    ): Boolean = wireless && askedAboveCap && reachedDiscovery && phoneEnded &&
        framesShown == 0L && seconds <= QUICK_DROP_SECONDS

    /** Pure, so it is unit-tested: the smaller picture, asked for because of a refusal, showed. */
    fun confirms(cappedByFallback: Boolean, refusedEarlierThisRun: Boolean, framesShown: Long): Boolean =
        cappedByFallback && refusedEarlierThisRun && framesShown >= CONFIRM_FRAMES

    /** Called once per session by SessionTrace, with what service discovery noted about it. */
    fun sessionEnded(route: String?, refused: Boolean, cappedByFallback: Boolean, framesShown: Long) {
        if (route == null) return
        val proven = LocalHotspotPolicy.CAPPED_RESOLUTION.resName + " / " + LocalHotspotPolicy.CAPPED_FRAME_RATE + " fps"
        if (refused) {
            val first = synchronized(lock) { refusedThisRun.add(route) }
            if (first) AppLog.w(
                "Video fallback: the phone hung up before any picture after being asked for more than H.264 $proven " +
                    "($route). The next sessions on this route ask for that instead."
            )
            return
        }
        val refusedEarlier = synchronized(lock) { route in refusedThisRun }
        if (!confirms(cappedByFallback, refusedEarlier, framesShown)) return
        val prefs = store ?: return
        if (remembered(prefs.getLong(route, 0L), System.currentTimeMillis())) return
        prefs.edit().putLong(route, System.currentTimeMillis()).apply()
        AppLog.i(
            "Video fallback: H.264 $proven worked on $route after the bigger picture was refused. " +
                "Remembered for ${KEEP_MS / 86_400_000} days, so the next drives start with it."
        )
    }

    /** For the report: the routes remembered, or "none". */
    fun describe(nowMs: Long = System.currentTimeMillis()): String {
        val kept = store?.all.orEmpty().filter { (_, v) -> v is Long && remembered(v, nowMs) }.keys.sorted()
        val run = synchronized(lock) { refusedThisRun.sorted() }
        return when {
            kept.isEmpty() && run.isEmpty() -> "none"
            else -> listOfNotNull(
                kept.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "remembered: "),
                run.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "this run: "),
            ).joinToString("; ")
        }
    }

    internal fun resetForTest() {
        synchronized(lock) { refusedThisRun.clear() }
        store = null
    }
}
