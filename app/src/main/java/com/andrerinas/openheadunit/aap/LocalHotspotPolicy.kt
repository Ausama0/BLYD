package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.utils.Settings

/**
 * Every decision about the app hotspot (Android's LocalOnlyHotspot, Settings.nativeApTransport 2)
 * that needs no Android class. The Android shell is
 * [com.andrerinas.openheadunit.connection.LocalHotspotCredentialsProvider].
 */
object LocalHotspotPolicy {
    fun preferredFiveGhzChannel(stationFrequency: Int?): Int =
        if (stationFrequency != null && stationFrequency in 5160..5895 && (stationFrequency - 5000) % 5 == 0)
            (stationFrequency - 5000) / 5 else 36

    /** Refuse ambiguous candidates rather than advertise a station/cellular address to the phone. */
    fun pick(
        candidates: List<ApInterfaceCandidate>,
        previousAddresses: Set<String>,
        upstreamInterfaces: Set<String> = emptySet(),
    ): ApInterfaceCandidate? =
        candidates.filter {
            it.isUp && !it.isLoopback && it.siteLocalIpv4 != null &&
                it.siteLocalIpv4 !in previousAddresses &&
                it.name !in upstreamInterfaces &&
                it.name.matches(Regex("(?:ap|wlan|swlan|softap)[0-9]+"))
        }.singleOrNull()

    /**
     * The addresses [pick] must not take as the new hotspot: every site-local address held before
     * the start, except the one our own previous reservation held ([ownPrevious], interface to
     * address). That reservation is closed, but its interface can still hold the address when the
     * snapshot is taken, and Android 11+ gives the next reservation the same address again: left in,
     * it made [pick] refuse the new hotspot and the start timed out after every re-init.
     */
    fun addressesBefore(candidates: List<ApInterfaceCandidate>, ownPrevious: Pair<String, String>?): Set<String> =
        candidates.mapNotNull { c -> c.siteLocalIpv4?.takeIf { ownPrevious == null || (c.name to it) != ownPrevious } }
            .toSet()

    fun eui64Mac(bytes: ByteArray): String? {
        if (bytes.size != 16 || bytes[0] != 0xfe.toByte() || bytes[1].toInt() and 0xc0 != 0x80 ||
            bytes[11] != 0xff.toByte() || bytes[12] != 0xfe.toByte()) return null
        val mac = byteArrayOf((bytes[8].toInt() xor 2).toByte(), bytes[9], bytes[10], bytes[13], bytes[14], bytes[15])
            .joinToString(":") { "%02x".format(it.toInt() and 255) }
        return mac.takeIf(NativeCredentialsPolicy::isUsableBssid)
    }

    // --- band ----------------------------------------------------------------------------------

    /**
     * The band the hotspot runs on. Every band is accepted: on DiLink 5.0 / Android 12 the hotspot
     * lands on the 2.4 GHz channel of the car's own Wi-Fi client, and refusing that left the route
     * with nothing at all. A 2.4 GHz or unknown band caps the video instead ([capsVideo]).
     */
    enum class Band(val label: String) {
        GHZ_2_4("2.4 GHz"),
        /** 5 GHz, or a higher band (6 / 60 GHz): either carries a full-rate stream. */
        GHZ_5("5 GHz"),
        UNKNOWN("unknown"),
    }

    /** `SoftApConfiguration.BAND_2GHZ`; 2 is 5 GHz, 4 is 6 GHz, 8 is 60 GHz. */
    private const val BAND_2GHZ = 1

    /**
     * The band a reservation's configuration names: `SoftApConfiguration.getBand()` (a mask) on
     * API 30+. Null when nothing was read; a mask that allows 2.4 GHz and another band is
     * [Band.UNKNOWN], because the platform may pick either.
     */
    fun bandFromConfigMask(mask: Int?): Band? = when {
        mask == null || mask <= 0 -> null
        mask == BAND_2GHZ -> Band.GHZ_2_4
        (mask and BAND_2GHZ) == 0 -> Band.GHZ_5
        else -> Band.UNKNOWN
    }

    /** `WifiConfiguration.apBand` below API 30: 0 is 2.4 GHz, 1 is 5 GHz, -1 is any. */
    fun bandFromLegacyApBand(apBand: Int?): Band? = when (apBand) {
        null -> null
        0 -> Band.GHZ_2_4
        1 -> Band.GHZ_5
        else -> Band.UNKNOWN
    }

    fun bandFromFrequency(mhz: Int?): Band = when {
        mhz == null || mhz <= 0 -> Band.UNKNOWN
        mhz in 2400..2500 -> Band.GHZ_2_4
        mhz >= 4900 -> Band.GHZ_5
        else -> Band.UNKNOWN
    }

    /** A settled live reading of the radio outranks the configuration; with neither, unknown. */
    fun resolveBand(liveMhz: Int?, configBand: Band?): Band =
        if (liveMhz != null && liveMhz > 0) bandFromFrequency(liveMhz) else configBand ?: Band.UNKNOWN

    /** The band hint [com.andrerinas.openheadunit.connection.LegacyHotspotRadio.read] decodes a bare channel number with. */
    fun radioBandHint(band: Band?): String? = when (band) {
        Band.GHZ_2_4 -> "2.4 GHz"
        Band.GHZ_5 -> "5 GHz"
        else -> null
    }

    // --- video cap -----------------------------------------------------------------------------

    /** What the frame rate is lowered to. The only other value the announcement can carry is 60. */
    const val CAPPED_FRAME_RATE = 30

    /** What the resolution is lowered to: the same ceiling upstream Open Headunit uses on 2.4 GHz. */
    val CAPPED_RESOLUTION: Settings.Resolution = Settings.Resolution._1280x720

    /**
     * Whether this session should be asked for at most [CAPPED_RESOLUTION] and [CAPPED_FRAME_RATE].
     * Only a wireless session on the app hotspot route, and only when that hotspot's band is not
     * known to be 5 GHz or higher: 2.4 GHz, unknown, and no band recorded at all (the hotspot went
     * down under the handshake) all cap. USB and every other route are never touched.
     */
    fun capsVideo(wirelessSession: Boolean, appHotspotRoute: Boolean, band: Band?): Boolean =
        wirelessSession && appHotspotRoute && band != Band.GHZ_5

    /**
     * The same cap for a Wi-Fi Direct session whose group is not on 5 GHz ([groupMhz] 0, unknown,
     * caps too). On a Seal 6 (BLYD 1.0.5) the phone joined a 2.4 GHz group, was asked for 1080p at
     * 60 fps, set up its channels and hung up 3 s later without a frame, while 720p at 30 fps held
     * for the whole drive over the 2.4 GHz app hotspot. The car's Wi-Fi Direct lands on 2.4 GHz
     * whenever the car itself is joined to a 2.4 GHz network: 5 GHz group creation then fails.
     */
    fun capsWifiDirect(wirelessSession: Boolean, wifiDirectRoute: Boolean, groupMhz: Int): Boolean =
        wirelessSession && wifiDirectRoute && groupMhz <= 4000

    /** Which rule caps a session; see [capFor]. */
    enum class Cap { NONE, APP_HOTSPOT, PROVEN }

    /**
     * The cap a session gets. [Cap.APP_HOTSPOT] is the app hotspot's own rule, as it has been since
     * 1.0.5: H.264 at 720p, or 1080p when H.265 is chosen in Settings ([usesHevc]). [Cap.PROVEN] is
     * the one picture that has held on this car's 2.4 GHz link, H.264 at 720p and 30 fps whatever
     * codec is chosen: for a Wi-Fi Direct group that is not on 5 GHz, and for a route on which the
     * phone refused more ([WirelessVideoFallback]). The app hotspot's rule wins when both apply.
     */
    fun capFor(hotspotCap: Boolean, wifiDirectCap: Boolean, fallbackCap: Boolean): Cap = when {
        hotspotCap -> Cap.APP_HOTSPOT
        wifiDirectCap || fallbackCap -> Cap.PROVEN
        else -> Cap.NONE
    }

    /**
     * The ceiling when the session can use H.265 instead: 1080p. HEVC carries about the same
     * picture in roughly half the bits H.264 needs, so 1080p H.265 fits the 2.4 GHz link that
     * 720p H.264 was capped for, and the picture is sharper on a 1080p-class car screen.
     */
    val HEVC_CAPPED_RESOLUTION: Settings.Resolution = Settings.Resolution._1920x1080

    /**
     * Whether a capped session asks for H.265 at [HEVC_CAPPED_RESOLUTION] rather than H.264 at
     * [CAPPED_RESOLUTION]. Only an explicit H.265 choice does, and only where HEVC decodes at all.
     *
     * Automatic codec choice used to pick H.265 on a reliable decoder (1.0.4). On a Seal 6
     * (DiLink 5.0, Qualcomm) every app hotspot session with it then ended seconds after the phone
     * connected, where the same route had held H.264 720p in 1.0.2 and 1.0.3. The phone, not the car,
     * decides whether it can encode H.265 for Android Auto, and the car cannot ask it first, so
     * automatic choice stays on H.264 until a car proves otherwise.
     */
    fun usesHevc(caps: Boolean, codecSetting: String, hevcReliable: Boolean, hevcSupported: Boolean): Boolean = when {
        !caps -> false
        codecSetting == "H.265" -> hevcSupported
        else -> false
    }

    /** The resolution ceiling for a capped session, by codec. */
    fun ceiling(caps: Boolean, hevc: Boolean): Settings.Resolution? = when {
        !caps -> null
        hevc -> HEVC_CAPPED_RESOLUTION
        else -> CAPPED_RESOLUTION
    }

    /** Only ever lowers: a user already on 30 stays there, and nobody is raised to 60. */
    fun cappedFrameRate(fpsLimit: Int, caps: Boolean): Int =
        if (caps) minOf(fpsLimit, CAPPED_FRAME_RATE) else fpsLimit

    // --- security ------------------------------------------------------------------------------

    enum class Security {
        /** WPA2-Personal: what the Bluetooth handshake tells the phone. */
        WPA2,
        /** WPA2/WPA3 transition: a phone told WPA2 joins it as WPA2. */
        WPA2_WPA3_TRANSITION,
        /** WPA3-Personal (SAE) only. The phone is told WPA2 and may refuse; tried anyway, with a warning. */
        WPA3_SAE_ONLY,
        /** Open or OWE: there is no network key to hand over. */
        NOT_JOINABLE,
    }

    /** `SoftApConfiguration.getSecurityType()`: 0 open, 1 WPA2, 2 WPA2/WPA3, 3 WPA3 SAE, 4/5 OWE. */
    fun security(type: Int): Security = when (type) {
        1 -> Security.WPA2
        2 -> Security.WPA2_WPA3_TRANSITION
        3 -> Security.WPA3_SAE_ONLY
        else -> Security.NOT_JOINABLE
    }

    /** A name for the log. Deliberately not the framework constant names. */
    fun securityName(type: Int): String = when (type) {
        0 -> "open"
        1 -> "WPA2-Personal"
        2 -> "WPA2/WPA3-Personal transition"
        3 -> "WPA3-Personal (SAE) only"
        4 -> "OWE transition"
        5 -> "OWE"
        else -> "type $type"
    }

    // --- failures ------------------------------------------------------------------------------

    /** `LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED`. */
    const val ERROR_TETHERING_DISALLOWED = 4

    /** `LocalOnlyHotspotCallback.ERROR_*` by name, for the log. */
    fun failureName(reason: Int): String = when (reason) {
        1 -> "ERROR_NO_CHANNEL"
        2 -> "ERROR_GENERIC"
        3 -> "ERROR_INCOMPATIBLE_MODE"
        4 -> "ERROR_TETHERING_DISALLOWED"
        else -> "reason $reason"
    }

    /**
     * A tethering restriction (DISALLOW_CONFIG_TETHERING) is a system policy: asking again cannot
     * change the answer. Everything else can clear by itself — another mode releasing the radio, a
     * channel freeing up, or DiAuto coming to the front ([failureHint]).
     */
    fun refusedForGood(reason: Int): Boolean = reason == ERROR_TETHERING_DISALLOWED

    /**
     * What ERROR_INCOMPATIBLE_MODE most likely means. Android answers it when the requesting app is
     * not in front — Android 8 to 10 want importance FOREGROUND (100); later Wi-Fi stacks may also
     * take a visible app (200) — and when the system hotspot is on. [importance] is this process's.
     */
    fun failureHint(reason: Int, importance: Int): String? = when {
        reason == 3 && importance > IMPORTANCE_VISIBLE ->
            "BLYD is not in front (${importanceName(importance)}); Android starts this hotspot only for an app on screen"
        reason == 3 && importance > IMPORTANCE_FOREGROUND ->
            "BLYD is not on screen (${importanceName(importance)}); this Android may start the hotspot only for the app on screen, " +
                "or the system hotspot holds the radio"
        reason == 3 -> "another Wi-Fi mode (the system hotspot) may hold the radio"
        reason == 1 -> "the radio has no channel free for a hotspot"
        else -> null
    }

    private const val IMPORTANCE_FOREGROUND = 100
    private const val IMPORTANCE_VISIBLE = 200

    /** `ActivityManager.RunningAppProcessInfo.importance` by name. */
    fun importanceName(importance: Int): String = when (importance) {
        100 -> "foreground"
        125 -> "foreground service"
        150 -> "top sleeping"
        200 -> "visible"
        230 -> "perceptible"
        300 -> "service"
        325 -> "top sleeping"
        350 -> "can't save state"
        400 -> "cached"
        1000 -> "gone"
        else -> "importance $importance"
    } + " ($importance)"

    // --- restarts ------------------------------------------------------------------------------

    /** Restarts after a failure before the provider stops and waits for the next credential request. */
    const val MAX_RESTARTS = 5
    const val FIRST_RESTART_DELAY_MS = 2_000L
    const val MAX_RESTART_DELAY_MS = 30_000L
    /** A hotspot that served this long before it failed starts a fresh budget. */
    const val STABLE_RUN_MS = 60_000L
    /** A credential request restarts a stopped hotspot at most this often. */
    const val REFRESH_RESTART_GAP_MS = 10_000L

    /** Consecutive failures, counting this one. [heldReadyMs] is how long it served; 0 if never ready. */
    fun failuresAfter(previous: Int, heldReadyMs: Long): Int =
        if (heldReadyMs >= STABLE_RUN_MS) 1 else previous + 1

    /** How long to wait before the restart after the [failures]th consecutive failure; null: give up. */
    fun restartDelayMs(failures: Int): Long? = when {
        failures <= 0 -> 0L
        failures > MAX_RESTARTS -> null
        else -> minOf(FIRST_RESTART_DELAY_MS shl (failures - 1), MAX_RESTART_DELAY_MS)
    }

    /** Why the hotspot is not running while its route is still wanted. */
    enum class Idle {
        /** A restart is scheduled. */
        BACKING_OFF,
        /** The budget ran out, or the user has something to fix: the next credential request retries. */
        WAITING_FOR_REQUEST,
        /** Nothing this app does changes the answer: tethering disallowed, Android too old, no key. */
        REFUSED_FOR_GOOD,
    }

    enum class RefreshAction { REPUBLISH, IGNORE, RESTART_NOW }

    /**
     * What a credential request does. A running or starting hotspot is only re-published, never
     * restarted. A stopped one is started again — at most every [REFRESH_RESTART_GAP_MS], since the
     * handshake asks every few seconds — unless it is stopped for good or no longer wanted.
     */
    fun onRefresh(running: Boolean, wanted: Boolean, idle: Idle?, sinceLastAttemptMs: Long): RefreshAction = when {
        running -> RefreshAction.REPUBLISH
        !wanted || idle == null || idle == Idle.REFUSED_FOR_GOOD -> RefreshAction.IGNORE
        sinceLastAttemptMs < REFRESH_RESTART_GAP_MS -> RefreshAction.IGNORE
        else -> RefreshAction.RESTART_NOW
    }
}
