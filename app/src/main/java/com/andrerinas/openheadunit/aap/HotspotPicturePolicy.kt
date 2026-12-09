package com.andrerinas.openheadunit.aap

import android.content.Context
import android.content.SharedPreferences
import com.andrerinas.openheadunit.utils.AppLog

/**
 * The frame rates the app hotspot offers the phone (BLYD 1.0.7).
 *
 * Up to 1.0.6 a session over the app hotspot on 2.4 GHz was asked for one picture: H.264, 720p,
 * 30 fps. The resolution is what the phone accepts on that link (both 1080p requests were answered
 * with a hang-up), but nothing ever tied the frame rate to it, and Android Auto's picture is small:
 * about a megabit a second on this car, against a link that carries tens. So the phone is now
 * offered the same 720p picture twice, at 60 fps first and at 30 fps second, and picks. Both have
 * the same size, margins and density, so the layout and the touch mapping do not depend on which
 * it takes.
 *
 * It takes itself back in three ways. The first two are per app install; all are named in the log
 * and the first two in the report:
 *  - the phone hangs up before any picture after the double offer ([WirelessVideoFallback.isRefusal]):
 *    the next sessions get the single 30 fps offer of 1.0.6, at once and for [PENDING_KEEP_MS];
 *    when that then shows a picture it is kept for [REFUSED_KEEP_MS];
 *  - a session at 60 fps whose frames arrived late ([LinkLateness.tooSlow]): the next sessions get
 *    the single 30 fps offer for [SLOW_KEEP_MS], then 60 is tried again;
 *  - the car's own Wi-Fi is joined to a 2.4 GHz network when the session starts (BLYD 1.0.8): the
 *    hotspot shares that network's channel, and on the first car that ran the double offer that
 *    way (2026-12-08, the phone picked 60) a tenth of the frames came more than 100 ms behind.
 *    That session gets 30 fps, which is what Wi-Fi Direct on 2.4 GHz gets; the next one is judged
 *    afresh, so 60 comes back by itself once the car leaves that network.
 *
 * A fps limit of 30 in Settings, or the boost switch off, gives the single offer of 1.0.6.
 */
object HotspotPicturePolicy {
    const val FULL_RATE = 60

    /** A refusal that the smaller offer has not confirmed yet: a day. */
    const val PENDING_KEEP_MS = 24L * 60 * 60 * 1000

    /** A confirmed refusal: 30 days, as for the other routes. */
    const val REFUSED_KEEP_MS = 30L * 24 * 60 * 60 * 1000

    /** A link that was too slow at 60 fps: 7 days, then it gets another try. */
    const val SLOW_KEEP_MS = 7L * 24 * 60 * 60 * 1000

    private const val PREFS = "hotspot_picture"
    private const val KEY_PENDING = "refused_pending_at"
    private const val KEY_REFUSED = "refused_at"
    private const val KEY_SLOW = "slow_at"
    private const val KEY_LAST = "last_session"

    @Volatile private var store: SharedPreferences? = null

    fun attach(context: Context) {
        if (store == null) store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /**
     * Pure. The frame rates to offer, best first. [appHotspotCap] is the app hotspot's own band
     * rule in force (not the proven cap of another route), [hevc] its 1080p H.265 lift, which
     * keeps the one offer it had.
     */
    fun frameRates(appHotspotCap: Boolean, capped: Boolean, hevc: Boolean, boost: Boolean, fpsLimit: Int, held: Boolean): List<Int> {
        val single = LocalHotspotPolicy.cappedFrameRate(fpsLimit, capped)
        return if (appHotspotCap && !hevc && boost && fpsLimit >= FULL_RATE && !held)
            listOf(FULL_RATE, LocalHotspotPolicy.CAPPED_FRAME_RATE) else listOf(single)
    }

    /** Pure. A clock that went backwards keeps the memory. */
    fun within(atMs: Long, nowMs: Long, keepMs: Long): Boolean = atMs > 0L && nowMs - atMs < keepMs

    const val SHARED_CHANNEL_REASON = "the car's own Wi-Fi is on a 2.4 GHz network, and the hotspot shares its channel"

    /**
     * Why the 60 fps offer is being held back now, or null when it is not. [carWifiOn24Ghz] is
     * [com.andrerinas.openheadunit.utils.CarWifiStation] as the session starts; it needs no memory.
     */
    fun holdReason(nowMs: Long = System.currentTimeMillis(), carWifiOn24Ghz: Boolean = false): String? {
        if (carWifiOn24Ghz) return SHARED_CHANNEL_REASON
        val prefs = store ?: return null
        return when {
            within(prefs.getLong(KEY_REFUSED, 0L), nowMs, REFUSED_KEEP_MS) ->
                "the phone hung up on the 60 fps offer before, and 30 fps worked"
            within(prefs.getLong(KEY_PENDING, 0L), nowMs, PENDING_KEEP_MS) ->
                "the phone hung up right after the 60 fps offer"
            within(prefs.getLong(KEY_SLOW, 0L), nowMs, SLOW_KEEP_MS) ->
                "frames arrived late at 60 fps on this link"
            else -> null
        }
    }

    /**
     * Called once per session by SessionTrace. [offeredFull] says the double offer went out,
     * [chosenFps] what the phone started (null when it never started video), [refused] that it
     * hung up before any picture, [link] the session's lateness numbers.
     */
    fun sessionEnded(
        appHotspot: Boolean,
        offeredFull: Boolean,
        chosenFps: Int?,
        refused: Boolean,
        framesShown: Long,
        link: LinkLateness.Stats?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!appHotspot) return
        val prefs = store ?: return
        if (offeredFull) {
            if (refused) {
                prefs.edit().putLong(KEY_PENDING, nowMs).apply()
                AppLog.w(
                    "Hotspot picture: the phone hung up before any picture after being offered 720p at 60 and " +
                        "30 fps. The next sessions get the single 30 fps offer of BLYD 1.0.6."
                )
                return
            }
            if (framesShown <= 0L) return
            val late = link?.latePercent ?: 0
            prefs.edit().putString(KEY_LAST, "${chosenFps ?: "?"} fps, $framesShown frames, $late% late").apply()
            if (chosenFps == FULL_RATE && link != null && LinkLateness.tooSlow(link)) {
                prefs.edit().putLong(KEY_SLOW, nowMs).apply()
                AppLog.w(
                    "Hotspot picture: $late% of this session's frames arrived more than ${LinkLateness.LATE_MS} ms late " +
                        "at 60 fps. The next sessions ask for 30 fps for ${SLOW_KEEP_MS / 86_400_000} days."
                )
            }
            return
        }
        // The single offer, after a refusal of the double one: the smaller picture showing is what
        // turns "it hung up once" into "it refuses 60 fps".
        if (framesShown >= WirelessVideoFallback.CONFIRM_FRAMES &&
            within(prefs.getLong(KEY_PENDING, 0L), nowMs, PENDING_KEEP_MS) &&
            !within(prefs.getLong(KEY_REFUSED, 0L), nowMs, REFUSED_KEEP_MS)
        ) {
            prefs.edit().putLong(KEY_REFUSED, nowMs).remove(KEY_PENDING).apply()
            AppLog.i(
                "Hotspot picture: 30 fps worked after the 60 fps offer was refused. Remembered for " +
                    "${REFUSED_KEEP_MS / 86_400_000} days."
            )
        }
    }

    /** The boost switch was turned: what was learned is forgotten, so the next session starts afresh. */
    fun forget() {
        store?.edit()?.clear()?.apply()
    }

    /** For the report. */
    fun describe(nowMs: Long = System.currentTimeMillis()): String {
        val prefs = store ?: return "not read"
        val last = prefs.getString(KEY_LAST, null)
        return (holdReason(nowMs)?.let { "30 fps only: $it" } ?: "60 fps offered") +
            (last?.let { "; last session $it" } ?: "")
    }

    internal fun resetForTest() {
        store = null
    }
}
