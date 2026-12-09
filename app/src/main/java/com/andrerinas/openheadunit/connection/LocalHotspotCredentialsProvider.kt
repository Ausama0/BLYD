package com.andrerinas.openheadunit.connection

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.StringRes
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.ApInterfaceCandidate
import com.andrerinas.openheadunit.aap.LocalHotspotPolicy
import com.andrerinas.openheadunit.aap.LocalHotspotPolicy.Band
import com.andrerinas.openheadunit.aap.LocalHotspotPolicy.Idle
import com.andrerinas.openheadunit.aap.LocalHotspotPolicy.RefreshAction
import com.andrerinas.openheadunit.aap.LocalHotspotPolicy.Security
import com.andrerinas.openheadunit.aap.NativeCredentialsPolicy
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.InterfaceMacReader
import com.andrerinas.openheadunit.utils.WirelessStatus
import kotlinx.coroutines.*
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.Executor

/**
 * The app hotspot (Settings.nativeApTransport 2): an app-owned LocalOnlyHotspot reservation. Never
 * changes saved Wi-Fi or global tethering settings, so it needs no system hotspot switch — only a
 * system-level tethering restriction refuses it.
 *
 * While the route is wanted (from [start] until [stop]) a failure, or Android stopping the hotspot,
 * restarts it after a growing delay ([LocalHotspotPolicy.restartDelayMs]). Once that budget is
 * spent the next credential request ([refresh]) starts it again. Before this the first failure left
 * the hotspot dead until the app restarted.
 */
class LocalHotspotCredentialsProvider(private val context: Context, private val scope: CoroutineScope) {
    private val main = Handler(Looper.getMainLooper())
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    // All state changes, including framework callbacks and final publication, run on main.
    private var generation = 0
    /** The route is wanted: [start] was called and [stop] was not. Restarts happen only while true. */
    private var wanted = false
    /** An attempt is in flight or its reservation is live. */
    private var requested = false
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var resolveJob: Job? = null
    private var timeout: Runnable? = null
    private var restart: Runnable? = null
    private var ready: Credentials? = null
    private var readySinceMs = 0L
    private var lastAttemptAtMs = 0L
    /** Consecutive failures; reset by [start], and by a run that held ([LocalHotspotPolicy.STABLE_RUN_MS]). */
    private var failures = 0
    /** Why nothing is running while [wanted], or null while an attempt is in flight or live. */
    private var idle: Idle? = null
    private var lastFailure: String? = null
    /** The custom 5 GHz request (API 33, 36+) was refused once; later attempts use the standard one. */
    private var fiveGhzRequestRefused = false
    private var attemptUsedFiveGhzRequest = false
    private var lastToast: Pair<Int, Long>? = null
    /**
     * The interface and address our last reservation held. That reservation is closed, but on a
     * re-init its interface still holds the address when the next start takes its snapshot, and
     * Android 11+ hands the new reservation the same address. Written by the resolver.
     */
    @Volatile private var ownPair: Pair<String, String>? = null
    private var listener: ((String, String, String, String) -> Unit)? = null
    private var invalidated: (() -> Unit)? = null

    private class Credentials(val ssid: String, val key: String, val ip: String, val bssid: String)

    fun setCredentialsListener(value: (String, String, String, String) -> Unit) { listener = value }
    fun setInvalidatedListener(value: () -> Unit) { invalidated = value }

    fun start() { main.post {
        if (requested) { publish(); return@post }
        wanted = true
        cancelRestart()
        failures = 0
        idle = null
        attempt()
    } }

    /**
     * A credential request. Re-publishes a running hotspot and never restarts one; starts a stopped
     * one again while the route is wanted (see [LocalHotspotPolicy.onRefresh]).
     */
    fun refresh() { main.post {
        val sinceLastAttempt = SystemClock.elapsedRealtime() - lastAttemptAtMs
        when (LocalHotspotPolicy.onRefresh(requested, wanted, idle, sinceLastAttempt)) {
            RefreshAction.REPUBLISH -> publish()
            RefreshAction.RESTART_NOW -> {
                AppLog.i("LocalHotspot: credentials requested while the hotspot is down (${idle?.name}; last failure: $lastFailure); starting it now")
                if (idle == Idle.WAITING_FOR_REQUEST) failures = 0
                cancelRestart()
                attempt()
            }
            RefreshAction.IGNORE -> lastFailure?.let {
                AppLog.w("LocalHotspot: credentials unavailable: $it (sdk=${Build.VERSION.SDK_INT}, ${idle?.name ?: "not wanted"})")
            }
        }
    } }

    fun stop() { main.post { stopOnMain() } }

    private fun attempt() {
        if (Build.VERSION.SDK_INT < 26) {
            halt(Idle.REFUSED_FOR_GOOD, "the app hotspot needs Android 8 or later", R.string.app_hotspot_toast_needs_android_8)
            return
        }
        lastFailure = null
        idle = null
        requested = true
        lastAttemptAtMs = SystemClock.elapsedRealtime()
        val token = ++generation
        logStationBand()
        val before = LocalHotspotPolicy.addressesBefore(interfaces(), ownPair)
        val upstreams = upstreamInterfaces()
        timeout = Runnable {
            if (current(token)) fail("the hotspot did not become ready within ${START_TIMEOUT_MS / 1000} s")
        }.also { main.postDelayed(it, START_TIMEOUT_MS) }
        try {
            AppLog.i("LocalHotspot: starting (attempt ${failures + 1}) Android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} with Wi-Fi client enabled=${wifi.isWifiEnabled}")
            startReservation(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(value: WifiManager.LocalOnlyHotspotReservation) {
                    if (!current(token) || reservation != null) { value.close(); return }
                    reservation = value
                    WirelessStatus.clear(WirelessStatus.Problem.APP_HOTSPOT_BLOCKED)
                    WirelessStatus.clear(WirelessStatus.Problem.APP_HOTSPOT_REFUSED)
                    resolve(token, value, before, upstreams)
                }
                override fun onStopped() {
                    if (current(token)) fail("Android stopped the hotspot")
                }
                override fun onFailed(reason: Int) {
                    if (current(token)) onRefused(reason)
                }
            })
        } catch (_: SecurityException) {
            halt(Idle.WAITING_FOR_REQUEST,
                "Android refused the request (SecurityException): Location must be on, and Location and Nearby devices allowed",
                R.string.app_hotspot_toast_permission)
        } catch (e: Exception) {
            // IllegalStateException while an earlier request of this app has no answer yet.
            fail("the start threw ${e.javaClass.simpleName}")
        }
    }

    private fun onRefused(reason: Int) {
        val importance = processImportance()
        val name = LocalHotspotPolicy.failureName(reason)
        val hint = LocalHotspotPolicy.failureHint(reason, importance)
        AppLog.w("LocalHotspot: Android refused the hotspot: $name; process is ${LocalHotspotPolicy.importanceName(importance)}" +
            (hint?.let { "; $it" } ?: ""))
        if (attemptUsedFiveGhzRequest && !LocalHotspotPolicy.refusedForGood(reason)) {
            fiveGhzRequestRefused = true
            AppLog.i("LocalHotspot: the 5 GHz request was refused; the next attempt asks for the standard hotspot")
        }
        if (LocalHotspotPolicy.refusedForGood(reason)) {
            WirelessStatus.report(WirelessStatus.Problem.APP_HOTSPOT_BLOCKED)
            halt(Idle.REFUSED_FOR_GOOD, "tethering is disallowed on this unit ($name)", R.string.app_hotspot_toast_blocked)
        } else {
            WirelessStatus.report(WirelessStatus.Problem.APP_HOTSPOT_REFUSED)
            fail("Android refused the hotspot ($name)")
        }
    }

    // On DiLink 5.0 / Android 12 the Qualcomm stack places the hotspot on the channel of the car's
    // own Wi-Fi client while that client is associated, which is usually 2.4 GHz. An app cannot
    // drop the association (WifiManager.disconnect() does nothing for an app targeting Android 10+),
    // so this only records it. Every band is accepted; 2.4 GHz caps the video instead.
    @Suppress("DEPRECATION")
    private fun logStationBand() {
        if (Build.VERSION.SDK_INT < 26) return
        val connection = runCatching { wifi.connectionInfo }.getOrNull() ?: return
        if (connection.supplicantState != android.net.wifi.SupplicantState.COMPLETED) return
        val mhz = connection.frequency
        // The hotspot and the car's own Wi-Fi connection share one radio, and on BYD's Android 12
        // the hotspot is 2.4 GHz whatever is asked for. While the car stays connected to another
        // network the radio divides its time between the two, which is what makes the picture
        // lag. An app cannot disconnect it (WifiManager.disconnect() is a no-op from Android 10),
        // so say once how the driver can.
        if (!stationHintShown) {
            stationHintShown = true
            main.post {
                com.andrerinas.openheadunit.utils.ToastUtils.showToast(
                    context, com.andrerinas.openheadunit.R.string.app_hotspot_station_hint,
                    android.widget.Toast.LENGTH_LONG, true
                )
            }
        }
        if (LocalHotspotPolicy.bandFromFrequency(mhz) != Band.GHZ_2_4) {
            AppLog.i("LocalHotspot: the car's Wi-Fi client is connected on $mhz MHz; the hotspot shares the radio with it.")
            return
        }
        AppLog.i("LocalHotspot: the car's Wi-Fi client is connected on $mhz MHz (2.4 GHz); the hotspot will probably share that channel. Disconnecting the car from that network should make the picture smoother.")
    }

    /** Once per app run: the tip about the car's own Wi-Fi connection slowing the hotspot. */
    @Volatile private var stationHintShown = false

    private fun startReservation(callback: WifiManager.LocalOnlyHotspotCallback) {
        attemptUsedFiveGhzRequest = false
        // Android 13 accepts a custom LOHS configuration. BYD's Android 12 build accepts
        // the same entry point but returns a 2.4 GHz hotspot regardless of the requested
        // band (observed 2026-09-28 with the Wi-Fi client both on and off), so Android 11/12
        // keep the standard reservation and take the band it reports.
        if ((Build.VERSION.SDK_INT == 33 || Build.VERSION.SDK_INT >= 36) && !fiveGhzRequestRefused) {
            try {
                val builder = SoftApConfiguration.Builder()
                SoftApConfiguration.Builder::class.java.getMethod("setSsid", String::class.java)
                    .invoke(builder, "BLYD-${UUID.randomUUID().toString().take(6)}")
                SoftApConfiguration.Builder::class.java.getMethod("setPassphrase", String::class.java, Int::class.javaPrimitiveType)
                    .invoke(builder, UUID.randomUUID().toString().replace("-", "").take(20), SoftApConfiguration.SECURITY_TYPE_WPA2_PSK)
                @Suppress("DEPRECATION")
                val stationFrequency = runCatching { wifi.connectionInfo?.frequency }.getOrNull()
                val channel = LocalHotspotPolicy.preferredFiveGhzChannel(stationFrequency)
                try {
                    SoftApConfiguration.Builder::class.java.getMethod("setChannel", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                        .invoke(builder, channel, SoftApConfiguration.BAND_5GHZ)
                } catch (_: NoSuchMethodException) {
                    // Android 11 has no setChannel(channel, band); the band alone still pins 5 GHz.
                    SoftApConfiguration.Builder::class.java.getMethod("setBand", Int::class.javaPrimitiveType)
                        .invoke(builder, SoftApConfiguration.BAND_5GHZ)
                }
                val method = if (Build.VERSION.SDK_INT >= 36) "startLocalOnlyHotspotWithConfiguration" else "startLocalOnlyHotspot"
                WifiManager::class.java.getMethod(method, SoftApConfiguration::class.java, Executor::class.java,
                    WifiManager.LocalOnlyHotspotCallback::class.java)
                    .invoke(wifi, builder.build(), Executor { main.post(it) }, callback)
                attemptUsedFiveGhzRequest = true
                AppLog.i("LocalHotspot: requested 5 GHz channel $channel reservation with normal app permission")
                return
            } catch (failure: ReflectiveOperationException) {
                if (failure.cause != null && failure.cause !is SecurityException && failure.cause !is UnsupportedOperationException) {
                    AppLog.w("LocalHotspot: 5 GHz request rejected (${failure.cause!!.javaClass.simpleName}); falling back to the standard reservation")
                }
            } catch (_: SecurityException) {
                // No privileged permission is requested to enable this optional path.
            }
        }
        wifi.startLocalOnlyHotspot(callback, main)
        AppLog.i("LocalHotspot: requested the standard reservation; its band is read once it starts")
    }

    private fun current(token: Int) = requested && generation == token

    /** Ends the running attempt, if any. Leaves [wanted], the failure count and [idle] alone. */
    private fun teardown() {
        requested = false
        generation++
        timeout?.let(main::removeCallbacks); timeout = null
        resolveJob?.cancel(); resolveJob = null
        val owned = reservation
        reservation = null
        ready = null
        readySinceMs = 0L
        servingBand = null
        runCatching { owned?.close() }
    }

    private fun cancelRestart() {
        restart?.let(main::removeCallbacks); restart = null
    }

    private fun stopOnMain() {
        wanted = false
        cancelRestart()
        teardown()
        failures = 0
        idle = null
        fiveGhzRequestRefused = false
        // A problem with a route that no longer runs is no longer a problem; a new start reports again.
        WirelessStatus.clear(WirelessStatus.Problem.APP_HOTSPOT_BLOCKED)
        WirelessStatus.clear(WirelessStatus.Problem.APP_HOTSPOT_REFUSED)
    }

    private fun endAttempt(reason: String) {
        lastFailure = reason
        AppLog.w("LocalHotspot: $reason")
        teardown()
        invalidated?.invoke()
    }

    /** A failure that may clear by itself: restart after a delay while the budget lasts. */
    private fun fail(reason: String) {
        val heldMs = if (readySinceMs > 0L) SystemClock.elapsedRealtime() - readySinceMs else 0L
        endAttempt(reason)
        if (!wanted) return
        failures = LocalHotspotPolicy.failuresAfter(failures, heldMs)
        val delayMs = LocalHotspotPolicy.restartDelayMs(failures)
        if (delayMs == null) {
            idle = Idle.WAITING_FOR_REQUEST
            AppLog.w("LocalHotspot: giving up after $failures failures in a row; the next credential request (Connect) starts it again")
            toast(R.string.app_hotspot_toast_gave_up)
            return
        }
        idle = Idle.BACKING_OFF
        AppLog.i("LocalHotspot: restart ${failures} of ${LocalHotspotPolicy.MAX_RESTARTS} in ${delayMs} ms")
        restart = Runnable {
            restart = null
            if (wanted && !requested) attempt()
        }.also { main.postDelayed(it, delayMs) }
    }

    /** A failure that a restart on a timer cannot fix: wait for a credential request, or for good. */
    private fun halt(kind: Idle, reason: String, @StringRes message: Int) {
        endAttempt(reason)
        if (!wanted) return
        idle = kind
        AppLog.w("LocalHotspot: not restarting " +
            if (kind == Idle.REFUSED_FOR_GOOD) "until the route is chosen again" else "until the next credential request")
        toast(message)
    }

    // The same advice is shown at most once a minute: a credential request can retry every 10 s.
    private fun toast(@StringRes message: Int) {
        val now = SystemClock.elapsedRealtime()
        val last = lastToast
        if (last != null && last.first == message && now - last.second < 60_000L) return
        lastToast = message to now
        runCatching { Toast.makeText(context, context.getString(message), Toast.LENGTH_LONG).show() }
    }

    private fun publish() {
        ready?.let { listener?.invoke(it.ssid, it.key, it.ip, it.bssid) }
    }

    private fun processImportance(): Int = runCatching {
        ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }.importance
    }.getOrDefault(-1)

    @Suppress("DEPRECATION")
    private fun resolve(token: Int, owned: WifiManager.LocalOnlyHotspotReservation, before: Set<String>, upstreams: Set<String>) {
        resolveJob = scope.launch(Dispatchers.IO) {
            try {
                val modern = if (Build.VERSION.SDK_INT >= 30) owned.softApConfiguration else null
                val legacy = if (modern == null) owned.wifiConfiguration else null
                val ssid = modern?.ssid ?: legacy?.SSID
                val key = modern?.passphrase ?: legacy?.preSharedKey
                // The Bluetooth handshake always tells the phone WPA2-Personal.
                val securityType = if (modern != null) modern.securityType
                    else if (legacy?.allowedKeyManagement?.get(android.net.wifi.WifiConfiguration.KeyMgmt.WPA2_PSK) == true) 1
                    else -1
                val security = LocalHotspotPolicy.security(securityType)
                AppLog.i("LocalHotspot: reservation security=" +
                    if (securityType < 0) "not WPA2 (Android ${Build.VERSION.RELEASE} configuration)" else LocalHotspotPolicy.securityName(securityType))
                if (security == Security.WPA3_SAE_ONLY) {
                    AppLog.w("LocalHotspot: this hotspot is WPA3-Personal (SAE) only, but the phone is told WPA2; the phone may refuse to join it. If it does, choose Wi-Fi Direct.")
                }
                if (ssid.isNullOrBlank() || key.isNullOrBlank() || security == Security.NOT_JOINABLE) {
                    withContext(Dispatchers.Main) {
                        if (current(token)) {
                            if (security == Security.NOT_JOINABLE) {
                                halt(Idle.REFUSED_FOR_GOOD, "the hotspot has no WPA2 network key, so the phone cannot be told how to join it",
                                    R.string.app_hotspot_toast_unsupported)
                            } else {
                                fail("Android reported no network name or network key for the hotspot")
                            }
                        }
                    }
                    return@launch
                }
                val configBand = if (modern != null) {
                    LocalHotspotPolicy.bandFromConfigMask(runCatching { modern.javaClass.getMethod("getBand").invoke(modern) as? Int }.getOrNull())
                } else {
                    LocalHotspotPolicy.bandFromLegacyApBand(runCatching { legacy?.javaClass?.getField("apBand")?.getInt(legacy) }.getOrNull())
                }
                AppLog.i("LocalHotspot: reservation band=${configBand?.label ?: "not stated"}")
                // The configured BSSID is often null. Only a newly assigned AP address is accepted;
                // the existing station, cellular interface and a foreign P2P group are excluded.
                // Where Wireless Extensions answer, a settled live reading of the radio outranks
                // the configuration's band; it is waited for briefly, never required.
                var radioDone = Build.VERSION.SDK_INT == 33 || Build.VERSION.SDK_INT >= 36
                val settledRadio = LegacyHotspotRadio.Settled()
                var radioInterface: String? = null
                var radioStarted = 0L
                var liveMhz: Int? = null
                while (isActive) {
                    val candidate = LocalHotspotPolicy.pick(interfaces(), before, upstreams + upstreamInterfaces())
                    if (candidate == null) {
                        delay(250)
                        continue
                    }
                    val ip = candidate.siteLocalIpv4!!
                    ownPair = candidate.name to ip
                    if (!radioDone) {
                        val now = SystemClock.elapsedRealtime()
                        if (radioInterface != candidate.name) {
                            radioInterface = candidate.name
                            radioStarted = now
                            settledRadio.observe(null, now)
                        }
                        val reading = LegacyHotspotRadio.read(candidate.name, LocalHotspotPolicy.radioBandHint(configBand))
                        val frequency = settledRadio.observe(reading.frequencyMHz, now)
                        when {
                            frequency != null -> {
                                liveMhz = frequency
                                radioDone = true
                                AppLog.i("LocalHotspot: live radio reading on ${candidate.name}: $frequency MHz")
                            }
                            reading.permanent || now - radioStarted >= RADIO_WAIT_MS -> {
                                radioDone = true
                                AppLog.i("LocalHotspot: the channel of ${candidate.name} cannot be read (${reading.error ?: "radio did not settle"}); the configuration decides the band")
                            }
                            else -> {
                                delay(250)
                                continue
                            }
                        }
                    }
                    val net = runCatching { NetworkInterface.getByName(candidate.name) }.getOrNull()
                    val mac = modern?.bssid?.toString()
                        ?.takeIf(NativeCredentialsPolicy::isUsableBssid)
                        ?: runCatching { net?.hardwareAddress?.joinToString(":") { "%02x".format(it.toInt() and 255) } }.getOrNull()
                            ?.takeIf(NativeCredentialsPolicy::isUsableBssid)
                        ?: runCatching {
                            net?.inetAddresses?.toList()?.filterIsInstance<Inet6Address>()
                                ?.firstNotNullOfOrNull { LocalHotspotPolicy.eui64Mac(it.address) }
                        }.getOrNull()
                        ?: InterfaceMacReader.fromSysfs(candidate.name)
                    if (mac != null && NativeCredentialsPolicy.isUsableBssid(mac)) {
                        val band = LocalHotspotPolicy.resolveBand(liveMhz, configBand)
                        val credentials = Credentials(ssid, key, ip, mac)
                        withContext(Dispatchers.Main) {
                            if (current(token) && reservation === owned) {
                                timeout?.let(main::removeCallbacks); timeout = null
                                ready = credentials
                                readySinceMs = SystemClock.elapsedRealtime()
                                servingBand = band
                                // A hotspot kept on 2.4 GHz while the car's own Wi-Fi is joined
                                // there shares that network's channel; the home screen says how
                                // the driver can end that.
                                val heldBack = band != Band.GHZ_5 &&
                                    com.andrerinas.openheadunit.utils.CarWifiStation.holdsNetworkOn24Ghz(
                                        com.andrerinas.openheadunit.utils.CarWifiStation.mhz(context), liveMhz ?: 0)
                                com.andrerinas.openheadunit.utils.WirelessStatus.setNetworkDetail(
                                    "App hotspot · ${band.label}" + (liveMhz?.let { " ($it MHz)" } ?: "") +
                                        (if (band == Band.GHZ_5) "" else " · picture limited for this link"),
                                    if (heldBack) com.andrerinas.openheadunit.utils.WirelessStatus.Advice.CAR_WIFI_ON_24GHZ else null
                                )
                                AppLog.i("LocalHotspot: ready on ${candidate.name} band=${band.label}" +
                                    (liveMhz?.let { " ($it MHz)" } ?: "") + "; " +
                                    (if (band == Band.GHZ_5) "full video" else "a session on it is asked for at most 720p") +
                                    "; no upstream internet required")
                                publish()
                            }
                        }
                        return@launch
                    }
                    delay(250)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                AppLog.w("LocalHotspot: resolve failed: ${e.javaClass.simpleName}")
                withContext(Dispatchers.Main) { if (current(token)) fail("the hotspot address could not be read") }
            }
        }
    }

    private fun interfaces(): List<ApInterfaceCandidate> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().map { net ->
            ApInterfaceCandidate(net.name, net.isLoopback, net.isUp,
                net.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress }?.hostAddress)
        }
    }.getOrDefault(emptyList())

    @Suppress("DEPRECATION")
    private fun upstreamInterfaces(): Set<String> = connectivity.allNetworks
        .mapNotNull { connectivity.getLinkProperties(it)?.interfaceName }.toSet()

    companion object {
        private const val START_TIMEOUT_MS = 25_000L
        /** How long a live radio reading is waited for once the AP interface is found. */
        private const val RADIO_WAIT_MS = 3_000L

        /**
         * The band of the app hotspot whose credentials are out, or null while none are. Read by
         * ServiceDiscoveryResponse to cap the video on 2.4 GHz ([LocalHotspotPolicy.capsVideo]).
         */
        @Volatile
        var servingBand: Band? = null
            private set
    }
}
