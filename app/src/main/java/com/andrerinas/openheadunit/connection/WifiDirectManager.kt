package com.andrerinas.openheadunit.connection

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.aap.NativeGroupFrequencyPolicy
import com.andrerinas.openheadunit.aap.NativeGroupBandPolicy
import com.andrerinas.openheadunit.aap.NativeHandoffPolicy
import com.andrerinas.openheadunit.aap.P2pOperatingChannelPolicy
import com.andrerinas.openheadunit.aap.P2pChannelPolicy
import com.andrerinas.openheadunit.utils.ToastUtils
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.InstalledPhoneLinkApps
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.WirelessStatus
import java.net.InetSocketAddress
import java.net.Socket



class WifiDirectManager(private val context: Context) : WifiP2pManager.ConnectionInfoListener, WifiP2pManager.GroupInfoListener {

    private companion object {
        private const val MAX_NATIVE_5GHZ_CREATE_RETRIES = 4

        /**
         * Set when building or submitting the band-restricted group request threw synchronously
         * with an exception that does not depend on timing (bad argument, unsupported operation,
         * missing method, refused permission). Such a request fails identically on every retry, so
         * retrying only adds about eight seconds to each connection. Process-wide, so a restart of
         * the app tries the band request again.
         */
        @Volatile private var bandRequestRejected: String? = null
        private const val MAX_NATIVE_5GHZ_BAND_MISMATCH_RETRIES = 2
        private const val MAX_NATIVE_STANDARD_CREATE_RETRIES = 3
        private const val NATIVE_GROUP_MODE_UNKNOWN = "unknown"
        private const val NATIVE_GROUP_MODE_5GHZ_REQUESTED = "5GHz requested"
        private const val NATIVE_GROUP_MODE_24GHZ_FORCED = "2.4GHz forced (debug)"
        private const val NATIVE_GROUP_MODE_STANDARD_FALLBACK = "standard fallback"
        private const val NATIVE_GROUP_MODE_STANDARD_LEGACY = "standard (no 5GHz API)"
        private const val NATIVE_GROUP_MODE_ANY_BAND = "band left to the unit"

        /**
         * The station channel (0 for not joined) on which this unit refused the 5 GHz request, or
         * null when it has not. Process-wide like [bandRequestRejected], but it stands only while
         * the unit's own Wi-Fi stays on that channel; see [NativeBandFailurePolicy].
         */
        @Volatile private var bandRefusedAtStationMhz: Int? = null

        /**
         * Set when this unit would not make a group from our own name and key with the band left
         * open ([createAnyBandGroup]). Process-wide: the system-named request is used from then on.
         */
        @Volatile private var anyBandConfigUnusable: String? = null
        // Native AA join recovery: if no phone joins the quiet-host group within this window,
        // tear it down and recreate a fresh one (bounded), dropping the forced 5GHz band after
        // a couple of tries. 60s not 30s — a live BT reconnect was observed taking ~35s even
        // when working, so 30s left no margin.
        private const val NATIVE_JOIN_TIMEOUT_MS = 60000L
        private const val MAX_NATIVE_JOIN_RECREATES = 4
        private const val NATIVE_FORCE_STANDARD_AFTER = 2
        private const val BSSID_SOURCE_STATIC = "static setting"

        /**
         * Set when a 5 GHz group request was accepted (createGroup onSuccess) and then no group ever
         * appeared - a driver that will not open the channel says yes and does nothing. Process-wide
         * like [bandRequestRejected] and deliberately not cleared by startNativeAaQuietHost(): every
         * start used to ask for 5 GHz again and wait on a group that never came.
         */
        @Volatile private var bandRequestNeverFormed: String? = null

        /** A create with no group and no answer for this long no longer counts as in progress. */
        private const val CREATE_PENDING_EXPIRY_MS = 20_000L
        /** How long an accepted create may take to produce a group before it is given up on. */
        private const val GROUP_FORMATION_TIMEOUT_MS = 10_000L
        /** removeGroup returns before the group is gone; how often and how long to look for that. */
        private const val REMOVAL_POLL_MS = 300L
        private const val REMOVAL_WAIT_CAP_MS = 5_000L
        /** After another app's group was found, look again at most this often. */
        private const val FOREIGN_RETRY_INTERVAL_MS = 30_000L

        /** Stable network name and key, kept across drives so the phone rejoins a known network. */
        private const val IDENTITY_PREFS = "wifi_direct_identity"
        private const val IDENTITY_NAME = "network_name"
        private const val IDENTITY_KEY = "network_key"
    }

    @Volatile private var manager: WifiP2pManager? = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var isGroupOwner = false
    private var isConnected = false
    // Fields for checkStuckRetryBurst() below: track how tightly consecutive
    // CONNECTION_CHANGED broadcasts repeat, to detect a stuck retry loop.
    private var lastConnChangedElapsedMs = 0L
    private var tightBurstCount = 0
    private val burstGapMs = 800L
    private val burstTriggerCount = 5

    /** Our own group is up: it formed and [onGroupInfoAvailable] took it as the current one. */
    @Volatile private var ownGroupUp = false

    /** elapsedRealtime() of the latest create attempt still waiting for its group, 0 when none. */
    @Volatile private var groupCreatingSince = 0L

    /**
     * Kept as a boolean for its many readers, but no longer a latch. It used to be set by a create and
     * cleared only by a result or a broadcast, so an accepted create whose group never formed left it
     * true for good and every later start returned at its guard. Now a create counts as pending for
     * [CREATE_PENDING_EXPIRY_MS] after its last attempt, and only a group that actually formed holds
     * it true beyond that.
     */
    private var isGroupCreatingOrCreated: Boolean
        get() = ownGroupUp || createPending()
        set(value) {
            if (value) {
                groupCreatingSince = SystemClock.elapsedRealtime()
            } else {
                groupCreatingSince = 0L
                ownGroupUp = false
            }
        }

    private fun createPending(): Boolean {
        val since = groupCreatingSince
        return since != 0L && SystemClock.elapsedRealtime() - since < CREATE_PENDING_EXPIRY_MS
    }

    /**
     * elapsedRealtime() when we asked for our group to go and have not yet seen it gone, 0 when
     * nothing is being removed. While set, a group of ours on the radio is the one leaving: it is not
     * handed to a phone, not band-checked, and its CONNECTION_CHANGED is not an outside removal.
     */
    private var ownRemovalStartedAt = 0L

    private fun ownRemovalPending(): Boolean {
        val since = ownRemovalStartedAt
        return since != 0L && SystemClock.elapsedRealtime() - since < REMOVAL_WAIT_CAP_MS + 1000L
    }

    /** Bumped on each createGroup call; identifies the group a 5 GHz band retry was started for. */
    private var createAttemptSerial = 0
    private var bandRetryForAttempt = -1

    /** Which request the create in flight was, for [onGroupNeverFormed]. */
    private enum class CreateKind { BAND_REQUEST, ANY_BAND_CONFIG, SYSTEM_NAMED }

    /** elapsedRealtime() of each takeover of an unused group; see [P2pIdleGroupTakeover]. */
    private val idleTakeovers = ArrayDeque<Long>()

    /** elapsedRealtime() of the last Connect press in BLYD, 0 for none; see [noteUserAskedToConnect]. */
    @Volatile private var userAskedAt = 0L

    /**
     * The request with our own name that the unit last accepted, until its group is up or replaced;
     * null otherwise. See the group-info handler: a group under another name while this is set is
     * the unit naming the group itself.
     */
    private var acceptedOwnNameCreate: CreateKind? = null

    /** Bumped to disarm a pending formation timeout; see [armFormationTimeout]. */
    private var formationCheck = 0
    /** One more standard create after a standard group was accepted and never formed, per start. */
    private var standardFormationRetried = false

    /** Repairs after our group was removed by someone else; see [P2pGroupRepair]. */
    private var externalRepairAttempts = 0
    private var externalRepairCheck = 0
    private var ownGroupUpAt = 0L
    private var ownGroupHadClient = false

    /** True after [foreignGroupDetected] stopped the session, until a start or a user stop. */
    private var stoppedByForeign = false
    private var lastForeignAttemptAt = 0L
    /** The "in use by another app" toast is shown once per run of detections, not every retry. */
    private var foreignToastShown = false
    private var foreignWaitLogged = false
    private var lastRemovalInProgressLog: String? = null
    // Guards against two concurrent checkGroupAndCreate() runs racing on the same teardown
    // (makeVisible() can be invoked twice back to back for one UI action). Cleared by a
    // bounded safety timeout in case a call site misses its own reset.
    @Volatile private var checkGroupAndCreateInFlight = false
    // Whether a phone has actually joined the group (not just that a group exists).
    // discoveryRunnable below re-advertises while this is false, and restarts if a
    // joined client disconnects.
    private var isClientConnected = false
    private val discoveryRunnable = object : Runnable {
        override fun run() {
            if (!sessionOwnership.current(generation)) return
            if (!isClientConnected) {
                // Skip while a teardown/recreate is in flight (reuse path or the stuck-retry
                // self-heal) — the group is disappearing/reforming underneath us, so a
                // discoverPeers() call here is wasted at best.
                if (!checkGroupAndCreateInFlight) {
                    startDiscovery()
                }
                handler.postDelayed(this, 10000L) // Repeat every 10s to stay visible
            }
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var localDeviceAddress: String? = null
    private var lastKnownBssid: String? = null
    private var isReceiverRegistered = false
    private var discoveredInterface: String? = null
    private var nativeGroupCreationMode = NATIVE_GROUP_MODE_UNKNOWN
    private var native5GhzBandMismatchRetries = 0

    /**
     * The band the current Native AA group was asked for. Only 5 GHz can be mismatched: a group
     * put on 2.4 GHz on purpose is on the band it was asked for, so it must not be remade.
     */
    private var nativeRequestedBand = NativeGroupBandPolicy.Band.UNSPECIFIED

    /**
     * True while a 5 GHz operating-channel restriction is in place on a pre-Q device. It lives in the
     * supplicant rather than here, so it has to be cleared deliberately - see [WifiP2pChannelCompat].
     */
    @Volatile
    private var legacyChannelRestrictionApplied = false

    /** One clear-and-retry per bring-up, so a unit that cannot host 5 GHz still gets a group. */
    private var legacyChannelFallbackUsed = false

    /**
     * Bumped by [stop]. Every P2P callback that continues into another framework call captures this
     * first and gives up if it has moved, because [stop] can cancel posted runnables but nothing can
     * cancel an `ActionListener` the framework is already holding - and those continuations create
     * groups. Without the fence, a user exit that lands mid-recovery removes the group and then a
     * continuation puts a new one up with no receiver, no watchdog and nobody expecting it, which is
     * exactly what the exit was for.
     */
    private val ownershipPrefs = context.getSharedPreferences("p2p_ownership", Context.MODE_PRIVATE)
    private val sessionOwnership = P2pSessionOwnership(ownershipPrefs.getString("network_name", null))
    private val generation get() = sessionOwnership.generation

    /** This unit's own Wi-Fi Direct name and network key; see [stableNetworkName]. */
    private val identityPrefs = context.getSharedPreferences(IDENTITY_PREFS, Context.MODE_PRIVATE)

    /** One token per checkGroupAndCreate run, so a stale safety timer cannot clear a later run's guard. */
    private var checkGroupAndCreateToken = 0

    /**
     * Bumped whenever the group these credentials describe stops being the current one.
     *
     * The delivery thread below waits up to 15s for an IP and then hands the SSID, passphrase and
     * BSSID it captured at spawn to the handshake. Nothing cancels it, and its IP fallback means it
     * always produces something - so a group torn down mid-wait still delivers, overwriting the live
     * group's credentials with a dead group's. The phone then joins a network that no longer exists
     * and sits on "Obtaining IP address" forever, having been told the truth about the wrong group.
     */
    @Volatile
    private var credentialsEpoch = 0

    /** The group the join watchdog is currently armed for, so repeat callbacks cannot push it out. */
    private var nativeJoinWatchdogSsid: String? = null

    /**
     * True when [stop] has run since [gen] was captured, meaning this continuation belongs to a
     * session that is over and must not create anything.
     */
    private fun supersededByStop(gen: Int, what: String): Boolean {
        if (sessionOwnership.current(gen)) return false
        AppLog.i("WifiDirectManager: $what abandoned - the manager was stopped while it was in flight.")
        return true
    }

    /** Says the frequency is unreadable once per group, not once per group-info callback. */
    private var lastFrequencyUnreadableSsid: String? = null

    /**
     * SSID of the last group reported as being on a channel most phones cannot join, so the several
     * [onGroupInfoAvailable] callbacks a single group produces are said once.
     *
     * The SSID and not the interface or the BSSID: Android generates a fresh DIRECT-xy-… per group,
     * it is populated on the very first callback, and it is never privacy-masked. `interface` is
     * null until an IP is up and the BSSID is often 02:00:00:00:00:00 here, so either would both
     * split one group across two identities and merge two groups into one.
     */
    private var lastUnfriendlyChannelSsid: String? = null
    private var lastCoexistenceSsid: String? = null
    private var lastNativeGroupStatusMessage: String? = null

    /** The credential set whose BSSID source was last reported, so repeat deliveries say it once. */
    private var lastBssidSourceReport: String? = null

    // Native AA join recovery state. The watchdog fires if the phone never joins our quiet-host
    // group; nativeRecreateCount bounds how many times we recreate before giving up.
    private var nativeRecreateCount = 0
    private val nativeJoinWatchdog = Runnable {
        if (isClientConnected) return@Runnable
        if (isNativeSessionConnected?.invoke() == true) {
            // Native joins are out-of-band over Bluetooth, not P2P invitation, so clientList (and
            // isClientConnected) can stay empty forever even on a fully working session.
            AppLog.i("WifiDirectManager: Native AA join watchdog fired but a session is already connected — cancelling recovery, not tearing down a working connection.")
            cancelNativeJoinWatchdog()
            nativeRecreateCount = 0
            return@Runnable
        }
        if (isNativeHandshakeInFlight?.invoke() == true) {
            // A handshake is exchanging credentials right now, or the phone is still joining on
            // credentials we just handed it; recreating here would hand out a new SSID mid-flight.
            AppLog.i("WifiDirectManager: Native AA join watchdog fired but a Bluetooth handshake or handoff is in flight — deferring recovery.")
            // The same watch goes on: a phone given credentials before this point still counts.
            keepWatchingNativeJoin()
            return@Runnable
        }
        val deliveredAt = nativeCredentialsDeliveredAt?.invoke()
        if (deliveredAt != null && !NativeJoinWatchdogPolicy.groupWasOfferedToAPhone(deliveredAt, nativeJoinWatchStartedAt)) {
            // Nobody joined because nobody was told about this group, so there is nothing wrong
            // with it to repair. Recreating it here changed the network name and password every
            // minute for a phone that had not arrived yet, and after two rounds dropped the group
            // to 2.4 GHz for the rest of the run (#59).
            if (!nativeJoinWaitLogged) {
                nativeJoinWaitLogged = true
                AppLog.i("WifiDirectManager: Native AA join watchdog fired, but no phone has been given this group's credentials yet — keeping the group and waiting.")
            }
            keepWatchingNativeJoin()
            return@Runnable
        }
        recoverNativeGroup("no phone joined within ${NATIVE_JOIN_TIMEOUT_MS / 1000}s")
    }
    // elapsedRealtime() when the current wait for a join began; see NativeJoinWatchdogPolicy.
    private var nativeJoinWatchStartedAt = 0L
    private var nativeJoinWaitLogged = false
    // Set by AapService: elapsedRealtime() of the last credentials handed to a phone, 0 if none.
    private var nativeCredentialsDeliveredAt: (() -> Long)? = null

    /** Checks again in a while without starting a new wait, so the start time stays as it is. */
    private fun keepWatchingNativeJoin() {
        handler.removeCallbacks(nativeJoinWatchdog)
        if (isNativeAaMode() && isGroupOwner && !isClientConnected && isNativeSessionConnected?.invoke() != true) {
            handler.postDelayed(nativeJoinWatchdog, NATIVE_JOIN_TIMEOUT_MS)
        }
    }

    private var onCredentialsReady: ((ssid: String, psk: String, ip: String, bssid: String) -> Unit)? = null
    // Set by AapService: whether NativeAaHandshakeManager has a live handshake in progress *or*
    // a delivered handoff still settling (the phone associating/doing DHCP after Type 3), so the
    // join watchdog/self-heal never tears the group down mid-exchange or mid-join.
    private var isNativeHandshakeInFlight: (() -> Boolean)? = null
    // Set by AapService: whether a real AA session is connected - isClientConnected can't tell
    // that apart from nobody joining (see nativeJoinWatchdog above).
    private var isNativeSessionConnected: (() -> Boolean)? = null
    // Set by AapService: called right before a native group is torn down, to invalidate any
    // not-yet-captured credentials in NativeAaHandshakeManager.
    private var onNativeGroupInvalidated: (() -> Unit)? = null

    fun setCredentialsListener(callback: (String, String, String, String) -> Unit) {
        this.onCredentialsReady = callback
    }

    fun setNativeHandshakeStateProvider(provider: () -> Boolean) {
        this.isNativeHandshakeInFlight = provider
    }

    fun setNativeSessionConnectedProvider(provider: () -> Boolean) {
        this.isNativeSessionConnected = provider
    }

    fun setNativeCredentialsDeliveredProvider(provider: () -> Long) {
        this.nativeCredentialsDeliveredAt = provider
    }

    fun setNativeGroupInvalidatedListener(callback: () -> Unit) {
        this.onNativeGroupInvalidated = callback
    }



    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    AppLog.i("WifiDirectManager: WIFI_P2P_STATE_CHANGED_ACTION state=$state")
                    sessionOwnership.setEnabled(state == WifiP2pManager.WIFI_P2P_STATE_ENABLED)
                    if (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        WirelessStatus.clear(WirelessStatus.Problem.WIFI_DIRECT_UNAVAILABLE)
                        val appSettings = com.andrerinas.openheadunit.App.provide(context).settings
                        val commManager = com.andrerinas.openheadunit.App.provide(context).commManager
                        val isConnectingOrConnected = commManager.isConnected ||
                            commManager.connectionState.value is com.andrerinas.openheadunit.connection.CommManager.ConnectionState.Connecting

                        if (sessionOwnership.requested && !isConnected && !isConnectingOrConnected && !isGroupCreatingOrCreated) {
                            if (appSettings.wifiConnectionMode == 2 && appSettings.helperConnectionStrategy == 1) {
                                AppLog.i("WifiDirectManager: P2P enabled, auto-starting WiFi Direct visibility")
                                makeVisible()
                            } else if (appSettings.wifiConnectionMode == 3) {
                                AppLog.i("WifiDirectManager: P2P enabled, auto-starting Native AA quiet host")
                                startNativeAaQuietHost()
                            }
                        }
                    } else {
                        // Hotspot mode can disable P2P while Wi-Fi itself remains enabled.
                        handler.removeCallbacksAndMessages(null)
                        credentialsEpoch++
                        checkGroupAndCreateInFlight = false
                        isGroupOwner = false
                        isGroupCreatingOrCreated = false
                        ownRemovalStartedAt = 0L
                        isConnected = false
                        isClientConnected = false
                        cancelNativeJoinWatchdog()
                        nativeRecreateCount = 0
                        // Only while a Wi-Fi Direct route is wanted: the receiver is live from init,
                        // and a hotspot route turning P2P off is not a problem for it.
                        if (sessionOwnership.requested) {
                            WirelessStatus.report(WirelessStatus.Problem.WIFI_DIRECT_UNAVAILABLE)
                        }
                    }
                }

                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                    }
                    device?.let {
                        if (com.andrerinas.openheadunit.App.provide(context).settings.wifiConnectionMode != 3) {
                            AppLog.i("WifiDirectManager: Local name: ${it.deviceName}, Address: ${it.deviceAddress}")
                        }
                        AapService.wifiDirectName.value = it.deviceName
                        localDeviceAddress = it.deviceAddress
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    if (!sessionOwnership.current(generation)) return
                    val networkInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    if (networkInfo?.isConnected == true) {
                        AppLog.i("WifiDirectManager: Connected. Requesting info...")
                        checkStuckRetryBurst()
                        // [FIX] Pre-fetch localDeviceAddress here so it's ready before
                        // onGroupInfoAvailable fires — reduces race condition window.
                        WifiDirectCompat.requestDeviceInfo(manager, channel) { address ->
                            if (localDeviceAddress == null || localDeviceAddress == "00:00:00:00:00:00" || localDeviceAddress == "02:00:00:00:00:00") {
                                AppLog.d("WifiDirectManager: Pre-fetched localDeviceAddress on connect: $address")
                                localDeviceAddress = address
                            }
                        }
                        manager?.requestConnectionInfo(channel, this@WifiDirectManager)
                        AapService.scanningState.value = false
                    } else {
                        // Read before the resets below: was a group of ours up until now?
                        val lostOwnGroup = ownGroupUp
                        val hadClient = isClientConnected || ownGroupHadClient
                        isConnected = false
                        isClientConnected = false
                        lastNativeGroupStatusMessage = null
                        // Only the "created" half. Our own recreate lands here too, between the
                        // removal and the new create, and clearing the pending create here let a
                        // credential refresh start a second creation chain alongside it.
                        ownGroupUp = false
                        cancelNativeJoinWatchdog()
                        if (lostOwnGroup && !ownRemovalPending() && !createPending()) {
                            onOwnGroupRemovedElsewhere(hadClient)
                        }
                    }
                }
            }
        }
    }

    init {
        try {
            if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WIFI_DIRECT)) {
                AppLog.i("WifiDirectManager: Device supports WiFi Direct. Initializing...")
                manager?.let { mgr ->
                    channel = mgr.initialize(context, context.mainLooper, null)

                    WifiDirectCompat.requestDeviceInfo(manager, channel) { address ->
                        AppLog.i("WifiDirectManager: requestDeviceInfo success: $address")
                        localDeviceAddress = address
                    }

                    registerReceiverIfNeeded()
                } ?: run {
                    AppLog.e("WifiDirectManager: WIFI_P2P_SERVICE manager is NULL!")
                }
            } else {
                AppLog.e("WifiDirectManager: Device does NOT report FEATURE_WIFI_DIRECT!")
            }
        } catch (e: SecurityException) {
            AppLog.w("WifiDirectManager: WiFi Direct unavailable — permission denied: ${e.message}")
        } catch (e: Exception) {
            AppLog.e("WifiDirectManager: Unexpected error in init", e)
        }
    }

    // Self-heals a stuck PROV-DISC retry loop (no AAP session ever connects, so nothing
    // triggers checkGroupAndCreate()'s own teardown) by detecting how tightly
    // CONNECTION_CHANGED repeats: ~200-300ms apart when stuck vs 1.1-1.9s on a real connection.
    @SuppressLint("MissingPermission")
    private fun checkStuckRetryBurst() {
        val appSettings = App.provide(context).settings
        val isHelperP2p = appSettings.wifiConnectionMode == 2 && appSettings.helperConnectionStrategy == 1
        val isNative = appSettings.wifiConnectionMode == 3
        if ((!isHelperP2p && !isNative) || !isGroupOwner) {
            tightBurstCount = 0
            return
        }

        val now = SystemClock.elapsedRealtime()
        val gap = now - lastConnChangedElapsedMs
        lastConnChangedElapsedMs = now

        tightBurstCount = if (gap in 1 until burstGapMs) tightBurstCount + 1 else 1

        if (tightBurstCount >= burstTriggerCount) {
            AppLog.w("WifiDirectManager: Detected $tightBurstCount CONNECTION_CHANGED repeats <${burstGapMs}ms apart — stuck retry loop against an already-consumed group. Self-healing.")
            tightBurstCount = 0
            if (isNative) {
                if (isNativeHandshakeInFlight?.invoke() == true) {
                    AppLog.i("WifiDirectManager: Native AA stuck-retry-burst detected but a Bluetooth handshake is in flight — skipping recovery.")
                    return
                }
                // Native quiet-host has no discovery loop; recreate the group (bounded), the
                // same class of self-heal as the helper path.
                recoverNativeGroup("stuck PROV-DISC retry loop")
                return
            }
            val mgr = manager
            val ch = channel
            if (mgr != null && ch != null) {
                // A replacement is on its way, so the removal below is not an empty radio.
                isGroupCreatingOrCreated = true
                removeOwnedGroup(mgr, ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { createNewGroup(0) }
                    override fun onFailure(reason: Int) {
                        AppLog.w("WifiDirectManager: removeGroup during stuck-loop self-heal failed: ${getP2pErrorString(reason)}")
                        createNewGroup(0)
                    }
                })
            }
        }
    }

    private fun registerReceiverIfNeeded() {
        if (isReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            isReceiverRegistered = true
            AppLog.d("WifiDirectManager: BroadcastReceiver registered.")
        } catch (e: Exception) {
            AppLog.e("WifiDirectManager: Failed to register receiver", e)
        }
    }

    @SuppressLint("MissingPermission")
    override fun onConnectionInfoAvailable(info: WifiP2pInfo) {
        if (!sessionOwnership.current(generation)) return
        if (info.groupFormed) {
            AapService.scanningState.value = false

            val goIp = info.groupOwnerAddress?.hostAddress ?: "unknown"
            AppLog.i("WifiDirectManager: Group formed. Owner: $isGroupOwner, GO IP: $goIp")

            if (info.isGroupOwner) {
                // [FIX] requestDeviceInfo is async — call requestGroupInfo only AFTER the callback
                // fires so that localDeviceAddress is guaranteed to be set before onGroupInfoAvailable
                // runs. This eliminates the race condition that caused empty BSSIDs on Android 12+.
                WifiDirectCompat.requestDeviceInfo(manager, channel) { address ->
                    AppLog.i("WifiDirectManager: Updated localDeviceAddress via requestDeviceInfo: $address")
                    localDeviceAddress = address
                    manager?.requestGroupInfo(channel, this@WifiDirectManager)
                }
                // Fallback: if requestDeviceInfo is not supported (< API 29), call directly
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    manager?.requestGroupInfo(channel, this)
                }
            } else if (info.groupOwnerAddress != null) {
                isConnected = true
                isGroupOwner = false
                Thread {
                    var socket: Socket? = null
                    try {
                        AppLog.i("WifiDirectManager: Pinging Phone (GO) at $goIp to announce tablet...")
                        socket = Socket()
                        socket.connect(InetSocketAddress(info.groupOwnerAddress, 5289), 2000)
                    } catch (e: Exception) {
                        AppLog.w("WifiDirectManager: Ping to GO failed: ${e.message}")
                    } finally {
                        try { socket?.close() } catch (e: Exception) {}
                    }
                }.start()
            }
        } else {
            AppLog.d("WifiDirectManager: onConnectionInfoAvailable: group not formed yet")
            isConnected = false
            isGroupOwner = false
        }
    }

    private var groupInfoRetries = 0

    @SuppressLint("MissingPermission")
    override fun onGroupInfoAvailable(group: android.net.wifi.p2p.WifiP2pGroup?) {
        if (!sessionOwnership.current(generation)) return
        if (group != null && group.isGroupOwner) {
            sessionOwnership.observeCreatedGroup(true, group.networkName)
            if (!sessionOwnership.owns(true, group.networkName)) {
                // The unit accepted a request with our own name and then brought a group up under
                // another one: it names its groups itself. Read as another app's, that group would
                // stop the route on every start. It is the group our request made, so it is removed
                // as ours and the system-named request, which expects any name, is used instead.
                val acceptedKind = acceptedOwnNameCreate
                if (acceptedKind != null && createPending() && !ownRemovalPending() && isNativeAaMode() &&
                    !group.networkName.isNullOrBlank() && group.clientList.isNullOrEmpty()) {
                    acceptedOwnNameCreate = null
                    if (acceptedKind == CreateKind.BAND_REQUEST) {
                        bandRequestNeverFormed = "accepted and the group came up under another name"
                    } else {
                        anyBandConfigUnusable = "accepted a group with our own name and brought it up under another name"
                    }
                    AppLog.w("WifiDirectManager: This unit accepted a group request with our own name and the group came up under another name. It names its groups itself, so the system-named request is used from now on in this run.")
                    sessionOwnership.adopt(group.networkName)
                    recreateNativeGroup(forceStandard = true)
                    return
                }
                // With nothing of ours being made or removed, an unused group is taken over the way
                // a start does it. While a create of ours is in flight it is left to the old path:
                // a second creation chain alongside the first is worse than waiting.
                if (!ownRemovalPending() && !createPending() && takeOverIfIdle(group)) {
                    recreateNativeGroup(forceStandard = false)
                } else {
                    foreignGroupDetected(group)
                }
                return
            }
            if (ownRemovalPending() || !sessionOwnership.isCurrent(group.networkName)) {
                if (!ownRemovalPending() && !createPending() && isNativeAaMode() &&
                    sessionOwnership.wasTakenOver(group.networkName)) {
                    // Taken over to be removed and still here: never ours to hand to a phone.
                    foreignGroupDetected(group)
                    return
                }
                if (!ownRemovalPending() && !createPending() && isNativeAaMode()) {
                    // Nothing of ours is being removed or created, so this leftover is the only
                    // group there is. Ignoring it would leave a phone with nothing, for good.
                    AppLog.i("WifiDirectManager: An earlier group of ours is still up with nothing replacing it; using it as the current group. SSID=${group.networkName}")
                    sessionOwnership.expect(group.networkName)
                } else {
                    // Ours, but on its way out: removeGroup returns before the group is gone, and a
                    // query in that window still sees it. Handing it out sends the phone to a
                    // network about to vanish; band-retrying it starts a second creation chain.
                    logRemovalInProgress(group.networkName)
                    return
                }
            }
            // A group of ours formed, so the formation timeout has nothing left to catch.
            formationCheck++
            isGroupOwner = true
            isConnected = true
            ownershipPrefs.edit().putString("network_name", group.networkName).apply()
        }
        val appSettings = com.andrerinas.openheadunit.App.provide(context).settings
        if (group != null) {
            // [FIX] Check if Location Services (GPS) are enabled.
            // On Android 10+, BSSID is often masked if GPS is OFF.
            try {
                val lm = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
                val isGpsEnabled = lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
                val isNetworkEnabled = lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
                AppLog.i("WifiDirectManager: System Location Check: GPS=$isGpsEnabled, Network=$isNetworkEnabled")
                if (!isGpsEnabled && !isNetworkEnabled) {
                    AppLog.w("WifiDirectManager: WARNING - Location Services are DISABLED. BSSID will likely be masked (00:00...)!")
                }
            } catch (e: Exception) {
                AppLog.w("WifiDirectManager: Failed to check Location Services status: ${e.message}")
            }

            groupInfoRetries = 0
            val ssid = group.networkName
            val psk = group.passphrase ?: ""
            val isOwner = group.isGroupOwner

            // [FIX] Track whether a phone client has actually joined our group.
            // If we are the Group Owner and the client list is empty, no phone has connected yet.
            // If the client list becomes non-empty, a phone joined — stop the discovery loop.
            // If the client list becomes empty again (phone disconnected), restart the loop.
            if (isOwner) {
                val clients = group.clientList
                val hadClient = isClientConnected
                isClientConnected = clients != null && clients.isNotEmpty()
                if (isClientConnected) {
                    // A phone joined — stop the native join watchdog and reset its budget.
                    cancelNativeJoinWatchdog()
                    nativeRecreateCount = 0
                }
                if (hadClient && !isClientConnected) {
                    // [BUG_FIX] Never rediscover on the Native AA path: it is a *quiet* host, the
                    // phone finds us by SSID from the credentials handed over Bluetooth, and
                    // discoverPeers() takes the group owner off-channel every 10 s. Starting that
                    // loop when a phone drops mid-DHCP leaves every retry stuck at "Obtaining IP
                    // address".
                    if (NativeHandoffPolicy.shouldRestartDiscovery(
                            nativeAaMode = isNativeAaMode(),
                            hadClient = hadClient,
                            hasClient = isClientConnected)) {
                        AppLog.i("WifiDirectManager: Client disconnected from P2P group. Restarting discovery loop.")
                        startDiscoveryLoop()
                    } else {
                        AppLog.i("WifiDirectManager: Client left the Native AA group; staying a quiet host instead of rediscovering.")
                    }
                    if (isNativeAaMode()) armNativeJoinWatchdog()
                }
            } else {
                isClientConnected = true
            }

            // [FIX] Robust interface detection. group.interface is often null on Android 11+ (hidden API)
            var iface = group.`interface`
            if (iface.isNullOrEmpty()) {
                iface = getInterfaceByIp("192.168.49.1")
                if (iface != null) {
                    AppLog.i("WifiDirectManager: Discovered interface name by IP 192.168.49.1: $iface")
                }
            }
            discoveredInterface = iface
            val isBssidSet = appSettings.staticBSSID != null && appSettings.staticBSSID != "0"

            var bssid = if (appSettings.staticBSSID == "0" || appSettings.staticBSSID == null) {
                getWifiDirectMac(iface)
            } else {
                appSettings.staticBSSID
            }
            // Where bssid came from, reported with the delivery below. Only reported: every branch
            // that sets it also sets this, and nothing reads it to decide the value.
            var bssidSource = if (isBssidSet) BSSID_SOURCE_STATIC
                else "hardware address of ${iface ?: "the first p2p/wlan/ap interface"}"
            if (isBssidSet) {
                AppLog.i("WifiDirectManager: Initial BSSID from App settings: $bssid")
            } else {
                AppLog.i("WifiDirectManager: Initial BSSID from scan: $bssid")
            }



            // Whether bssid was read from this group's own interface. Anything else below
            // (lastKnownBssid, device address, sysfs scan) may describe another group or
            // interface, so the wait loop still prefers the interface once it can name it.
            var bssidFromInterface = false
            if (!isBssidSet && isOwner && (bssid == "00:00:00:00:00:00" || bssid == "02:00:00:00:00:00")) {
                P2pInterfaceBssid.read(iface)?.let {
                    bssid = it
                    bssidFromInterface = true
                    bssidSource = "derived from $iface IPv6"
                    AppLog.i("WifiDirectManager: Resolved active group BSSID from interface IPv6 on $iface")
                }
            }

            // [FIX] Robust BSSID detection for masked MACs (00:00 or 02:00)
            if (bssid == "00:00:00:00:00:00" || bssid == "02:00:00:00:00:00") {
                AppLog.i("WifiDirectManager: BSSID is masked. Starting fallbacks...")

                // Fallback 1: Use last known valid BSSID
                if (!lastKnownBssid.isNullOrEmpty() && lastKnownBssid != "00:00:00:00:00:00" && lastKnownBssid != "02:00:00:00:00:00") {
                    AppLog.i("WifiDirectManager: Fallback 1 - Using lastKnownBssid: $lastKnownBssid")
                    bssid = lastKnownBssid!!
                    bssidSource = "last known"
                }
                // Fallback 2: Use captured localDeviceAddress
                else if (!localDeviceAddress.isNullOrEmpty() && localDeviceAddress != "00:00:00:00:00:00" && localDeviceAddress != "02:00:00:00:00:00") {
                    AppLog.i("WifiDirectManager: Fallback 2 - Using localDeviceAddress: $localDeviceAddress")
                    bssid = localDeviceAddress!!
                    bssidSource = "P2P device address"
                }
                // Fallback 3: Use group.owner.deviceAddress
                else {
                    val ownerAddr = group.owner?.deviceAddress
                    AppLog.i("WifiDirectManager: Fallback 3 - group.owner.deviceAddress: $ownerAddr")
                    if (!ownerAddr.isNullOrEmpty() && ownerAddr != "00:00:00:00:00:00" && ownerAddr != "02:00:00:00:00:00") {
                        AppLog.i("WifiDirectManager: Fallback 3 - Selected group.owner.deviceAddress: $ownerAddr")
                        bssid = ownerAddr
                        bssidSource = "group owner device address"
                    } else {
                        AppLog.i("WifiDirectManager: Fallback 4 - Attempting shell/sysfs for $iface...")
                        val shellMac = getMacFromShell(iface)
                        if (shellMac != null) {
                            AppLog.i("WifiDirectManager: Fallback 4 - Selected shell/sysfs MAC: $shellMac")
                            bssid = shellMac
                            bssidSource = "shell/sysfs read of ${iface ?: "the P2P interface"}"
                        } else {
                            // Fallback 5: Try Settings.Secure (Samsung/Pixel trick)
                            var resolved = false
                            try {
                                val secureMac = android.provider.Settings.Secure.getString(context.contentResolver, "wifi_p2p_device_address")
                                if (!secureMac.isNullOrEmpty() && secureMac != "00:00:00:00:00:00" && secureMac != "02:00:00:00:00:00") {
                                    AppLog.i("WifiDirectManager: Fallback 5 - Selected MAC from Settings.Secure: $secureMac")
                                    bssid = secureMac
                                    bssidSource = "Settings.Secure wifi_p2p_device_address"
                                    resolved = true
                                }
                            } catch (e: Exception) {
                                AppLog.w("WifiDirectManager: Fallback 5 failed: ${e.message}")
                            }

                            // Fallback 6: Reflect over WifiP2pGroup/WifiP2pDevice hidden fields for
                            // any unmasked MAC the public getters didn't expose (some OEM privacy
                            // hardening masks NetworkInterface/deviceAddress but leaves other
                            // internal fields populated).
                            if (!resolved) {
                                val reflectedMac = getMacFromReflection(group)
                                if (reflectedMac != null) {
                                    AppLog.i("WifiDirectManager: Fallback 6 - Selected MAC via reflection: $reflectedMac")
                                    bssid = reflectedMac
                                    bssidSource = "hidden group fields (reflection)"
                                } else {
                                    AppLog.w("WifiDirectManager: All fallbacks failed! BSSID is still zeroed.")
                                    bssidSource = "none (still masked)"
                                }
                            }
                        }
                    }
                }
            }

            if (bssid != "00:00:00:00:00:00" && bssid != "02:00:00:00:00:00") {
                lastKnownBssid = bssid
            }

            // Below API 29 there is nothing to read. WifiP2pGroup gained getFrequency() in Q, and
            // before that it carries no frequency at all - the supplicant callback is handed one and
            // discards it, so there is no field for reflection to find and the old attempt to guess
            // at "frequency"/"mFrequency" could only ever return 0. Reported once per group rather
            // than left as a bare 0, because every band decision downstream reads as "unknown" here
            // and a reader needs to know that is the platform's limit and not this unit's fault.
            var frequency = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                frequency = WifiDirectCompat.getGroupFrequency(group)
            } else if (ssid != lastFrequencyUnreadableSsid) {
                lastFrequencyUnreadableSsid = ssid
                AppLog.i(
                    "WifiDirectManager: this Android (API ${Build.VERSION.SDK_INT}) does not report a " +
                        "P2P group's frequency - WifiP2pGroup only carries it from API 29 - so the band " +
                        "below is unknown rather than missing. Read it from the phone's WiFi details, or " +
                        "from wpa_supplicant's own \"P2P: Set GO freq\" line."
                )
            }

            val band = if (frequency > 4000) "5GHz" else if (frequency > 0) "2.4GHz" else "unknown"
            val channelLabel = if (P2pChannelPolicy.is24GHz(frequency)) ", ${P2pChannelPolicy.describe(frequency)}" else ""
            AppLog.i("WifiDirectManager: onGroupInfoAvailable: SSID: $ssid, BSSID: $bssid, GO: $isOwner, IFACE: ${iface ?: "null"}, Freq: $frequency MHz ($band$channelLabel)")
            if (isOwner) {
                // Service discovery caps the picture on a group that is not on 5 GHz.
                WifiDirectLink.groupMhz = frequency
                // The same words the app hotspot uses for a link that gets the smaller picture.
                // When it is the car's own Wi-Fi that keeps the group off 5 GHz, the home screen
                // says so and offers the car's Wi-Fi settings: the driver can change that, BLYD
                // cannot.
                val heldBack = com.andrerinas.openheadunit.utils.CarWifiStation.holdsNetworkOn24Ghz(stationMhzNow(), frequency)
                com.andrerinas.openheadunit.utils.WirelessStatus.setNetworkDetail(
                    "Wi-Fi Direct · " + when {
                        frequency > 4000 -> "5 GHz ($frequency MHz)"
                        frequency > 0 -> "2.4 GHz ($frequency MHz) · picture limited for this link"
                        else -> "band unknown · picture limited for this link"
                    },
                    if (heldBack) com.andrerinas.openheadunit.utils.WirelessStatus.Advice.CAR_WIFI_ON_24GHZ else null
                )
            }

            // Runs before the channel report below, which is the order the Native AA branch used to
            // impose from inside itself: a group that is about to be torn down and remade on 5GHz
            // must not first tell the user to restart their WiFi. The retry regenerates the SSID
            // every time, so the report's per-SSID dedupe would not have suppressed the repeats.
            if (isNativeAaMode() && isOwner) {
                if (frequency > 4000) {
                    native5GhzBandMismatchRetries = 0
                } else if (shouldRetryNativeGroupFor5Ghz(frequency)) {
                    // One retry per group. This runs three or four times for one group, and each
                    // used to start its own remove-and-create chain. Keyed on the create attempt
                    // rather than the SSID, because the SSID is now the same for every group.
                    if (bandRetryForAttempt == createAttemptSerial) return
                    bandRetryForAttempt = createAttemptSerial
                    native5GhzBandMismatchRetries++
                    AppLog.w("WifiDirectManager: Native AA group was requested as 5GHz but came up on $frequency MHz ($band). Recreating 5GHz group (mismatch retry $native5GhzBandMismatchRetries/$MAX_NATIVE_5GHZ_BAND_MISMATCH_RETRIES).")
                    showToast("Native AA WiFi Direct started on $band. Retrying 5GHz...")
                    removeGroupAndRetryNative5Ghz()
                    return
                }
            }

            if (isOwner) markOwnGroupUp()

            if (isOwner) {
                logStationCoexistence(ssid, frequency)

                // A group above channel 11 is up and beaconing and still invisible to most phones:
                // a client in the FCC domain associates on channels 1-11 only and will not even
                // list the SSID in a scan, so the phone reports nothing worse than "can't find the
                // network". Report it and carry on — recreating the group does not help, because
                // the channel is picked when the WiFi radio comes up, not when the group is made:
                // measured on a unit where this failed as six recreates, 2467 MHz every time. Only
                // a WiFi restart, or a country code the driver will honour, moves it.
                //
                // Said once per group, not once per callback: requestGroupInfo() is issued from
                // several places, so this runs three or four times for one group.
                if (P2pChannelPolicy.isClientUnfriendly(frequency)) {
                    if (ssid != lastUnfriendlyChannelSsid) {
                        lastUnfriendlyChannelSsid = ssid
                        AppLog.e("WifiDirectManager: WiFi Direct group came up on ${P2pChannelPolicy.describe(frequency)} ($frequency MHz). Carrying on, but a phone limited to channels 1-11 will not find this network: it will scan and never see the SSID. Restarting this unit's WiFi, or giving it a WiFi country code, is what moves the group off channel 12/13.")
                        showToast("WiFi Direct is on ${P2pChannelPolicy.describe(frequency)}, which most phones cannot join. Restart WiFi and try again.")
                    }
                } else if (frequency > 0) {
                    lastUnfriendlyChannelSsid = null
                }
            }

            if (isNativeAaMode() && isOwner) {
                notifyNativeGroupStarted(ssid, frequency, band)
                // The group is up. If no phone joins within the window, recover (recreate fresh).
                armNativeJoinWatchdog(ssid)
            }

            if (ssid.isNotEmpty()) {
                // Wait for the IP address to be assigned to the interface
                val deliveryEpoch = credentialsEpoch
                Thread {
                    try {
                        var groupIface = iface
                        var ip = getWifiDirectIp(groupIface)
                        var deliveryBssid = bssid
                        var deliverySource = bssidSource
                        var fromInterface = bssidFromInterface
                        var retries = 0
                        val resolutionStarted = android.os.SystemClock.elapsedRealtime()
                        fun needsBssid() = !isBssidSet && isOwner &&
                            (deliveryBssid == "00:00:00:00:00:00" || deliveryBssid == "02:00:00:00:00:00")
                        // IPv6 can arrive after group info / IPv4. Wait within the existing
                        // bounded budget, without recreating an otherwise healthy group. Runs at
                        // least once, so a name found only now still gets its IPv6 read.
                        while (retries < 15 && deliveryEpoch == credentialsEpoch) {
                            // group.interface is hidden on Android 11+, and when group info lands
                            // before the kernel assigns the GO address the lookup above found
                            // nothing. Without a name the IPv6 read below can never succeed, so
                            // look again each pass: only the GO address, never a p2p name guess.
                            if (groupIface.isNullOrEmpty() && isOwner) {
                                groupIface = getInterfaceByIp("192.168.49.1")
                                if (groupIface != null) {
                                    AppLog.i("WifiDirectManager: Discovered interface name by IP 192.168.49.1 after group info: $groupIface")
                                    val found = groupIface
                                    handler.post { if (deliveryEpoch == credentialsEpoch) discoveredInterface = found }
                                }
                            }
                            if (!isBssidSet && isOwner && !fromInterface) {
                                P2pInterfaceBssid.read(groupIface)?.let {
                                    if (it != deliveryBssid) {
                                        AppLog.i("WifiDirectManager: Resolved active group BSSID from interface IPv6 on $groupIface after IP setup: $it (was $deliveryBssid)")
                                    }
                                    deliveryBssid = it
                                    deliverySource = "derived from $groupIface IPv6"
                                    fromInterface = true
                                    handler.post { if (deliveryEpoch == credentialsEpoch) lastKnownBssid = it }
                                }
                            }
                            if (P2pCredentialWaitPolicy.ready(
                                    ipReady = ip != null, owner = isOwner, staticOverride = isBssidSet,
                                    fromCurrentInterface = fromInterface, maskedBssid = needsBssid(),
                                    elapsedMillis = android.os.SystemClock.elapsedRealtime() - resolutionStarted,
                                )) break
                            AppLog.d("WifiDirectManager: Waiting for IP/BSSID on interface ${groupIface ?: "any p2p"} (Attempt ${retries + 1}/15)...")
                            Thread.sleep(1000)
                            ip = getWifiDirectIp(groupIface)
                            retries++
                        }
                        if (!isBssidSet && isOwner && !fromInterface && !needsBssid() && deliveryEpoch == credentialsEpoch) {
                            AppLog.w("WifiDirectManager: current-interface BSSID unavailable after bounded wait; using fallback BSSID")
                        }
                        if (needsBssid() && deliveryEpoch == credentialsEpoch) {
                            // Named here because the handshake abort that follows can only guess at
                            // location settings; this says what the interface actually carries.
                            AppLog.w(
                                "WifiDirectManager: could not recover this group's BSSID: " +
                                    "${P2pInterfaceBssid.describe(groupIface)}. " +
                                    "Set Static BSSID in Advanced settings on this firmware."
                            )
                        }

                        // For Native AA, we almost always expect 192.168.49.1 if we are GO
                        val finalIp = ip ?: (if (isOwner) "192.168.49.1" else null)
                        // False when finalIp is the assumed address above, not one read off the interface.
                        val ipFromInterface = ip != null
                        val waitedSeconds = retries
                        val ifaceLabel = groupIface ?: "(unnamed)"
                        // Read only to compare: a static setting still wins, as before. It is the one
                        // BSSID nothing else checks, and a wrong one is a join the phone refuses.
                        val staticConflict = if (isBssidSet && isOwner && deliverySource == BSSID_SOURCE_STATIC &&
                            deliveryEpoch == credentialsEpoch) {
                            liveGroupBssid(groupIface)?.takeIf { (_, live) -> !sameMac(live, deliveryBssid) }
                        } else null
                        if (deliveryEpoch != credentialsEpoch) {
                            AppLog.i(
                                "WifiDirectManager: not delivering credentials for $ssid - that group was " +
                                    "replaced while this was waiting for an IP, and the phone must not be " +
                                    "sent a network that no longer exists."
                            )
                        } else if (finalIp != null && deliveryBssid != null) {
                            // Deliver on the main handler alongside P2P callbacks, checking the
                            // epoch again in case the group changed while delivery was queued.
                            val readyBssid = deliveryBssid!!
                            val readySource = deliverySource
                            handler.post {
                                if (deliveryEpoch == credentialsEpoch) {
                                    if (ipFromInterface) {
                                        AppLog.i("WifiDirectManager: SUCCESS - Providing credentials to listener. SSID=$ssid, IP=$finalIp, BSSID=$readyBssid")
                                    } else {
                                        // Still delivered, as before: the phone may yet get an address.
                                        // Not called SUCCESS, because nothing confirmed this one.
                                        AppLog.w(
                                            "WifiDirectManager: the group interface $ifaceLabel never got an IPv4 " +
                                                "address in ${waitedSeconds}s, so the phone is given the assumed " +
                                                "group-owner address $finalIp. It may join and then hang on " +
                                                "\"Obtaining IP address\"."
                                        )
                                        AppLog.i("WifiDirectManager: Providing credentials to listener with the fallback IP. SSID=$ssid, IP=$finalIp, BSSID=$readyBssid")
                                    }
                                    reportBssidSource(ssid, readyBssid, readySource, staticConflict)
                                    onCredentialsReady?.invoke(ssid, psk, finalIp, readyBssid)
                                }
                            }
                        } else {
                            AppLog.e("WifiDirectManager: FAILED to get valid IP for credentials delivery.")
                        }
                    } catch (e: Exception) {
                        AppLog.e("WifiDirectManager: Error in credential delivery thread", e)
                    }
                }.start()
            }
        } else {
            if (groupInfoRetries < 20) {
                groupInfoRetries++
                AppLog.w("WifiDirectManager: Group info was null! Retrying in 1s (Attempt $groupInfoRetries/20)...")
                postSessionDelayed({
                    channel?.let { ch ->
                        manager?.requestGroupInfo(ch, this)
                    }
                }, 1000L)
            } else {
                AppLog.e("WifiDirectManager: FATAL: Group info remained null after 20 retries.")
                groupInfoRetries = 0
            }
        }
    }

    /**
     * Reports whether this unit is also joined to an ordinary WiFi network while hosting the group.
     *
     * One radio serving a station link and a group owner at once has to divide its time between
     * them, and on a single-channel chipset that shows up as the projected video and audio going
     * dead together for a few hundred milliseconds at a time, over and over, with nothing wrong
     * anywhere in the app. It is invisible from a log otherwise, and it is not rare: a dashcam or
     * a phone hotspot the unit reconnects to on its own is enough.
     *
     * Frequencies make the diagnosis exact when both are known: the same channel is shared airtime,
     * different channels means the radio is also retuning between them. Several head units report
     * the group frequency as 0, so say what is known and do not withhold the warning over it.
     *
     * Logged once per group rather than once per callback, because requestGroupInfo() is issued
     * several places, so this runs three or four times for one group.
     */
    private fun logStationCoexistence(ssid: String, groupFrequency: Int) {
        try {
            val wifiManager = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            val info = wifiManager.connectionInfo ?: return
            // supplicantState, not networkId or SSID. Both of those are redacted to -1 and
            // "<unknown ssid>" whenever the caller cannot satisfy the location gate, which on a
            // head unit is routine (the service runs without the projection activity in front),
            // so keying on either would silently report "not associated" on the newer Android
            // versions where this diagnosis is worth having. supplicantState survives redaction.
            if (info.supplicantState != android.net.wifi.SupplicantState.COMPLETED) {
                lastCoexistenceSsid = null
                return
            }
            if (ssid == lastCoexistenceSsid) return
            lastCoexistenceSsid = ssid

            val staFrequency = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                info.frequency
            } else 0
            val relation = when {
                staFrequency <= 0 || groupFrequency <= 0 -> "one of the two frequencies is unavailable"
                staFrequency == groupFrequency -> "same channel, the two networks share airtime"
                else -> "different channels, shared radio hardware may need to switch between them"
            }
            AppLog.w("WifiDirectManager: This unit is connected to another WiFi network while hosting the WiFi Direct group (station $staFrequency MHz, group $groupFrequency MHz: $relation). One radio serving both can stall projected video and audio together for a few hundred milliseconds at a time. Disconnecting the other network, or using the head unit hotspot instead, removes the contention.")
        } catch (e: Exception) {
            AppLog.d("WifiDirectManager: Could not read station state for coexistence check: ${e.message}")
        }
    }

    private fun getInterfaceByIp(targetIp: String): String? {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr.hostAddress == targetIp) return iface.name
                }
            }
        } catch (e: Exception) {}
        return null
    }

    /**
     * Says once per delivered credential set where its BSSID came from. The phone joins with a
     * WifiNetworkSpecifier that must match the BSSID exactly, and the log otherwise shows a value
     * without saying whether it was read from this group, remembered from another one, or typed.
     * Called on the main handler only.
     */
    private fun reportBssidSource(
        ssid: String,
        bssid: String,
        source: String,
        staticConflict: Pair<String, String>?
    ) {
        val key = "$ssid|$bssid|$source"
        if (key == lastBssidSourceReport) return
        lastBssidSourceReport = key
        AppLog.i("WifiDirectManager: BSSID source: $source")
        staticConflict?.let { (liveSource, live) ->
            AppLog.w(
                "WifiDirectManager: BSSID from the static setting ($bssid) differs from the live " +
                    "address ($live, $liveSource). The phone is sent the static one and will refuse the " +
                    "join if it is wrong. Clear Static BSSID in Advanced settings unless it was " +
                    "set on purpose."
            )
        }
    }

    /**
     * What the group interface itself says its address is, with where that came from, for
     * comparing against the static setting. Never used as the BSSID. A quiet read: unlike
     * [getWifiDirectMac] it logs nothing and looks only at [iface].
     */
    private fun liveGroupBssid(iface: String?): Pair<String, String>? {
        if (iface.isNullOrEmpty()) return null
        P2pInterfaceBssid.read(iface)?.let { return "derived from $iface IPv6" to it }
        return try {
            java.net.NetworkInterface.getByName(iface)?.hardwareAddress
                ?.joinToString(":") { String.format(java.util.Locale.ROOT, "%02X", it) }
                ?.takeIf { it != "00:00:00:00:00:00" && it != "02:00:00:00:00:00" }
                ?.let { "hardware address of $iface" to it }
        } catch (e: Exception) {
            null
        }
    }

    private fun sameMac(a: String?, b: String?): Boolean =
        a?.trim()?.replace('-', ':')?.uppercase() == b?.trim()?.replace('-', ':')?.uppercase()

    private fun getWifiDirectMac(ifaceName: String?): String {
        AppLog.d("WifiDirectManager: getWifiDirectMac for interface: ${ifaceName ?: "any"}")
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val mac = iface.hardwareAddress
                val macStr = if (mac != null) {
                    val sb = StringBuilder()
                    for (i in mac.indices) {
                        sb.append(String.format("%02X%s", mac[i], if (i < mac.size - 1) ":" else ""))
                    }
                    sb.toString()
                } else "null"

                AppLog.i("WifiDirectManager: Found interface: ${iface.name}, MAC: $macStr")

                // If we have a name, it must match.
                if (ifaceName != null && iface.name != ifaceName) continue

                // If we don't have a name, look for common P2P interface patterns
                if (ifaceName == null) {
                    val name = iface.name.lowercase()
                    if (!name.contains("p2p") && !name.contains("wlan") && !name.contains("ap")) continue
                }

                if (macStr != "null" && macStr != "00:00:00:00:00:00" && macStr != "02:00:00:00:00:00") {
                    AppLog.d("WifiDirectManager: Selected MAC for ${iface.name}: $macStr")
                    return macStr
                }
            }
        } catch (e: Exception) {
            AppLog.e("WifiDirectManager: Error scanning network interfaces", e)
        }
        AppLog.w("WifiDirectManager: No valid MAC found in NetworkInterface scan for ${ifaceName ?: "any"}")
        return "00:00:00:00:00:00"
    }

    private fun getWifiDirectIp(ifaceName: String?): String? {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                        // Prioritize explicitly requested interface
                        if (ifaceName != null && iface.name == ifaceName) return addr.hostAddress

                        // Fallback: search for 192.168.49.1 (Standard P2P GO IP)
                        if (addr.hostAddress == "192.168.49.1") return addr.hostAddress

                        // Fallback: search for any interface with "p2p" in name
                        if (ifaceName == null && iface.name.lowercase().contains("p2p")) return addr.hostAddress
                    }
                }
            }
        } catch (e: Exception) {
            AppLog.e("WifiDirectManager: Error getting local IP", e)
        }
        return null
    }

    @SuppressLint("MissingPermission")
    fun makeVisible() {
        sessionOwnership.start()
        registerReceiverIfNeeded()
        if (!sessionOwnership.enabled) return
        val mgr = manager ?: return
        val ch = channel ?: return

        // Ensure WiFi is enabled (Required for P2P)
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        if (!wifiManager.isWifiEnabled) {
            AppLog.w("WifiDirectManager: WiFi is disabled. Cannot start P2P discovery.")
            ToastUtils.showToast(context, context.getString(R.string.wifi_disabled_info), Toast.LENGTH_LONG)
            isGroupCreatingOrCreated = false
            return
        }

        isGroupCreatingOrCreated = true

        // Reflection Hack to set name
        try {
            val method = mgr.javaClass.getMethod("setDeviceName", WifiP2pManager.Channel::class.java, String::class.java, WifiP2pManager.ActionListener::class.java)
            method.invoke(mgr, ch, "OpenHU", object : WifiP2pManager.ActionListener {
                override fun onSuccess() { AppLog.i("WifiDirectManager: Name set to OpenHU") }
                override fun onFailure(reason: Int) {}
            })
        } catch (e: Exception) {}

        // 1. Stop any ongoing discovery
        mgr.stopPeerDiscovery(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { checkGroupAndCreate() }
            override fun onFailure(reason: Int) { checkGroupAndCreate() }
        })
    }

    @SuppressLint("MissingPermission")
    private fun checkGroupAndCreate() {
        if (!sessionOwnership.current(generation)) return
        if (checkGroupAndCreateInFlight) {
            AppLog.d("WifiDirectManager: checkGroupAndCreate already in flight, skipping duplicate call")
            return
        }
        checkGroupAndCreateInFlight = true
        // Keyed: an un-keyed timer from an earlier run fires 8s later and clears a guard this run
        // is relying on, which lets two teardown/create pairs run at once - the very race the flag
        // exists to prevent.
        val guardToken = ++checkGroupAndCreateToken
        val gen = generation
        postSessionDelayed({
            if (guardToken == checkGroupAndCreateToken) checkGroupAndCreateInFlight = false
        }, 8000L)

        isGroupOwner = false
        isConnected = false

        manager?.requestGroupInfo(channel) { group ->
            if (supersededByStop(gen, "group query")) return@requestGroupInfo
            if (group == null) {
                AppLog.i("No existing P2P group, creating new one")
                checkGroupAndCreateInFlight = false
                if (supersededByStop(gen, "group creation")) return@requestGroupInfo
                createNewGroup(0)
                return@requestGroupInfo
            }

            // Reusing an existing group desyncs the peer's WPS/PBC registrar into a tight
            // PROV-DISC retry storm (confirmed via live-device bisection against `ebab63a8`,
            // whose only change was skipping this teardown on reuse) — tear down and recreate
            // on every reuse rather than trying to detect which ones are broken.
            // NOTE: this used to also call deletePersistentGroup() to purge the profile (so a
            // plain createGroup() wouldn't reuse the same SSID/netId) — confirmed on-device that
            // call is rejected outright for every netId, including the profile's own real one.
            // Dropped; likely a permission this app doesn't hold.
            AppLog.i("WifiDirectManager: Existing P2P group found — removing and recreating fresh for a clean WPS/PBC registrar")
            // The next createGroup() call generates a brand-new GO interface with a new random
            // MAC — a cached BSSID from the group we're tearing down is now stale and must never
            // be delivered for the new one.
            lastKnownBssid = null
            removeOwnedGroup(manager, channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    checkGroupAndCreateInFlight = false
                    if (supersededByStop(gen, "group recreate")) return
                    createNewGroup(0)
                }
                override fun onFailure(reason: Int) {
                    AppLog.w("WifiDirectManager: removeGroup before recreate failed: ${getP2pErrorString(reason)}")
                    checkGroupAndCreateInFlight = false
                    if (supersededByStop(gen, "group recreate")) return
                    createNewGroup(0)
                }
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun createNewGroup(retryCount: Int) {
        val gen = generation
        if (supersededByStop(gen, "helper create")) return
        val mgr = manager ?: return
        val ch = channel ?: return

        if (isConnected || isGroupOwner) {
            AppLog.d("WifiDirectManager: Group already active/created (isConnected=$isConnected, isGroupOwner=$isGroupOwner). Skipping createGroup retry.")
            return
        }

        lastKnownBssid = null

        sessionOwnership.expectSystemName()
        beginCreateAttempt()
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (!sessionOwnership.created(gen)) return
                mgr.requestGroupInfo(ch, this@WifiDirectManager)
                AppLog.i("WifiDirectManager: P2P Group created (fresh this session).")
                isGroupOwner = true
                tightBurstCount = 0
                lastConnChangedElapsedMs = 0L
                startDiscoveryLoop()
            }
            override fun onFailure(reason: Int) {
                if (supersededByStop(gen, "helper create result")) return
                if (reason == 2 && retryCount < 3) { // 2 = BUSY
                    AppLog.w("WifiDirectManager: Chip is BUSY, retrying in 2s...")
                    postSessionDelayed({ createNewGroup(retryCount + 1) }, 2000L)
                } else {
                    AppLog.e("WifiDirectManager: createGroup failed: $reason")
                    groupCreationFailedCompletely()
                }
            }
        })
    }

    private fun startDiscoveryLoop() {
        handler.removeCallbacks(discoveryRunnable)
        handler.post(discoveryRunnable)
    }

    @SuppressLint("MissingPermission")
    private fun startDiscovery() {
        val ch = channel
        if (ch != null) {
            val appSettings = com.andrerinas.openheadunit.App.provide(context).settings
            if (appSettings.wifiConnectionMode == 2 && appSettings.helperConnectionStrategy == 1) {
                AapService.scanningState.value = true
            }
            manager?.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    // INFO, not DEBUG: discoverPeers() puts the P2P radio into find mode, sweeping
                    // the social channels, and on a single-radio unit hosting a group that is
                    // seconds of silence for everything already on it. Two reporters' captures show
                    // exactly that shape on this loop's ten-second cadence, and neither could be
                    // checked against it - the only line the loop left was at a level nobody is
                    // ever asked to capture. A search running under a live session is the anomaly,
                    // so say which case this is.
                    val sessionLive = isNativeSessionConnected?.invoke() == true
                    AppLog.i(
                        "WifiDirectManager: Discovery active - peer search running%s",
                        if (sessionLive) " while an Android Auto session is connected" else ""
                    )
                    if (appSettings.wifiConnectionMode == 2 && appSettings.helperConnectionStrategy == 1) {
                        postSessionDelayed({
                            if (!isClientConnected) {
                                AapService.scanningState.value = false
                            }
                        }, 2500L)
                    }
                }
                override fun onFailure(reason: Int) {
                    AppLog.w("WifiDirectManager: Discovery failed: $reason")
                    AapService.scanningState.value = false
                }
            })
        }
    }

    /**
     * Boomerang Hack: Briefly triggers system WiFi settings to wake up the radio.
     * Currently not used by default but kept in code for future use.
     */
    private fun triggerWifiSettings() {
        try {
            val intent = Intent().apply {
                component = android.content.ComponentName("com.android.settings", "com.android.settings.Settings\$WifiP2pSettingsActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                val intent = Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e2: Exception) {}
        }

        postSessionDelayed({
            try {
                val intent = Intent(context, com.andrerinas.openheadunit.main.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
                context.startActivity(intent)
            } catch (e: Exception) {}
        }, 800L)
    }

    @SuppressLint("MissingPermission")
    /** Credential refresh must not replace the network a Bluetooth handshake is waiting for. */
    fun refreshNativeAaCredentials() {
        val gen = generation
        handler.post {
            if (stoppedByForeign && !sessionOwnership.requested) {
                retryAfterForeignGroup()
                return@post
            }
            if (supersededByStop(gen, "credential refresh")) return@post
            val mgr = manager
            val ch = channel
            if (mgr == null || ch == null) {
                startNativeAaQuietHost()
            } else {
                mgr.requestGroupInfo(ch) { group ->
                    if (!supersededByStop(gen, "credential refresh result")) {
                        if (group != null) onGroupInfoAvailable(group)
                        else if (!isGroupCreatingOrCreated) startNativeAaQuietHost()
                    }
                }
            }
        }
    }

    /**
     * Connect was pressed in BLYD, by hand or by "Connect automatically": the user wants Android Auto
     * now. If another app's group had stopped this route it is looked at again at once, without the
     * [FOREIGN_RETRY_INTERVAL_MS] spacing, and for [P2pIdleGroupTakeover.USER_ASK_WINDOW_MS] an
     * unused group may be removed even where a CarPlay app is installed.
     */
    fun noteUserAskedToConnect() {
        // Set at once, not posted: a start already under way reads it from its callbacks.
        userAskedAt = SystemClock.elapsedRealtime()
        handler.post {
            if (stoppedByForeign && !sessionOwnership.requested && isNativeAaMode()) {
                AppLog.i("WifiDirectManager: Connect was pressed while another app's group held Wi-Fi Direct; looking again now.")
                startNativeAaQuietHost()
            }
        }
    }

    private fun userJustAsked(now: Long): Boolean =
        userAskedAt != 0L && now - userAskedAt < P2pIdleGroupTakeover.USER_ASK_WINDOW_MS

    /**
     * After another app's group stopped the session, a phone asking for details is the moment to look
     * again - nothing else ever did, so one CarPlay session ended Wi-Fi Direct until the next re-init.
     * At most once per [FOREIGN_RETRY_INTERVAL_MS]. The start only queries the radio and removes
     * nothing that is not ours, so the other app's group is never touched.
     */
    private fun retryAfterForeignGroup() {
        if (!isNativeAaMode()) return
        val since = SystemClock.elapsedRealtime() - lastForeignAttemptAt
        if (lastForeignAttemptAt != 0L && since < FOREIGN_RETRY_INTERVAL_MS) {
            if (!foreignWaitLogged) {
                foreignWaitLogged = true
                AppLog.i("WifiDirectManager: Another app held Wi-Fi Direct ${since / 1000}s ago; looking again in ${(FOREIGN_RETRY_INTERVAL_MS - since) / 1000}s at the earliest.")
            }
            return
        }
        AppLog.i("WifiDirectManager: A phone wants Wi-Fi Direct details and another app held the radio; checking whether it has let go. Its group is only looked at, never removed.")
        startNativeAaQuietHost()
    }

    @SuppressLint("MissingPermission")
    /**
     * Whether this unit's group is up on 2.4 GHz and making it again would ask for 5 GHz afresh
     * ([NativeBandFailurePolicy.worthAskingAgain]). Read-only; the service decides what to do.
     * It asks about a group whose frequency has been read, so it is false from stop() until the
     * next group has formed, and by then that group's own request has renewed the memory.
     */
    fun wouldAskForFiveGhzAgain(): Boolean =
        com.andrerinas.openheadunit.utils.CarWifiStation.is24Ghz(WifiDirectLink.groupMhz) &&
            bandRequestRejected == null && bandRequestNeverFormed == null &&
            NativeBandFailurePolicy.worthAskingAgain(bandRefusedAtStationMhz, stationMhzNow())

    fun startNativeAaQuietHost() {
        sessionOwnership.start()
        stoppedByForeign = false
        registerReceiverIfNeeded()
        if (!sessionOwnership.enabled) {
            // The receiver only reports this while a route is wanted, and it may have heard the
            // radio go off before anything wanted one.
            WirelessStatus.report(WirelessStatus.Problem.WIFI_DIRECT_UNAVAILABLE)
            return
        }
        if (isGroupCreatingOrCreated) return
        isGroupCreatingOrCreated = true
        var mgr = manager
        var ch = channel

        if (mgr == null || ch == null) {
            AppLog.w("WifiDirectManager: manager ($mgr) or channel ($ch) is null. Attempting re-init...")
            try {
                val newManager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
                val newChannel = newManager?.initialize(context, context.mainLooper, null)
                if (newManager != null && newChannel != null) {
                    manager = newManager
                    channel = newChannel
                    mgr = newManager
                    ch = newChannel
                    AppLog.i("WifiDirectManager: Re-init successful and fields updated.")
                    registerReceiverIfNeeded()
                } else {
                    AppLog.e("WifiDirectManager: Re-init failed. Cannot start Quiet Host.")
                    isGroupCreatingOrCreated = false
                    return
                }
            } catch (e: Exception) {
                AppLog.e("WifiDirectManager: Exception during re-init", e)
                isGroupCreatingOrCreated = false
                return
            }
        }

        // Ensure WiFi is enabled (Required for P2P)
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        if (!wifiManager.isWifiEnabled) {
            AppLog.i("WifiDirectManager: WiFi is disabled but needed for Native AA. Attempting to enable...")
            if (Build.VERSION.SDK_INT < 29) {
                @Suppress("DEPRECATION")
                wifiManager.isWifiEnabled = true
            } else {
                showToast("Native AA requires Wi-Fi. Please turn it on.")
                // We return for now, the user must turn it on. In the future we could open settings.
                isGroupCreatingOrCreated = false
                return
            }
            // Wait a bit for WiFi to wake up
            postSessionDelayed({
                if (isGroupCreatingOrCreated) {
                    isGroupCreatingOrCreated = false
                    startNativeAaQuietHost()
                }
            }, 2000L)
            return
        }

        AppLog.i("WifiDirectManager: startNativeAaQuietHost() requested. Removing old group if any...")
        nativeGroupCreationMode = NATIVE_GROUP_MODE_UNKNOWN
        lastNativeGroupStatusMessage = null
        native5GhzBandMismatchRetries = 0
        nativeRequestedBand = NativeGroupBandPolicy.Band.UNSPECIFIED
        legacyChannelFallbackUsed = false
        lastUnfriendlyChannelSsid = null
        lastCoexistenceSsid = null
        lastFrequencyUnreadableSsid = null
        nativeJoinWatchdogSsid = null
        nativeRecreateCount = 0
        standardFormationRetried = false
        bandRetryForAttempt = -1
        // Not reset here: bandRequestNeverFormed (process-wide, so each start stops asking for a
        // band this unit never delivered) and externalRepairAttempts (repairs come through here).
        cancelNativeJoinWatchdog()
        recreateNativeGroup(forceStandard = false)
    }

    private fun delayedCreateQuietGroup(retryCount: Int) {
        postSessionDelayed({ createQuietGroup(retryCount) }, 500L)
    }

    @SuppressLint("MissingPermission")
    private fun createQuietGroup(retryCount: Int) {
        val gen = generation
        if (supersededByStop(gen, "native create")) return
        val mgr = manager ?: return
        val ch = channel ?: return
        isGroupCreatingOrCreated = true

        // Read once per attempt rather than held in a field: the setting is written between runs on
        // a rig, and a group made after the write must be the one the write asked for.
        val appSettings = App.provide(context).settings
        val force24 = appSettings.debugForceP2pBand24
        val band = NativeGroupBandPolicy.bandFor(force24)
        val bandLabel = NativeGroupBandPolicy.label(band)

        AppLog.i("WifiDirectManager: Attempting createGroup for Native AA (Attempt $retryCount)...")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !force24) {
            bandRequestRejected?.let { rejected ->
                AppLog.i("WifiDirectManager: Skipping the $bandLabel band request: this device rejected it earlier in this run ($rejected). Using standard createGroup.")
                standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
                return
            }
            bandRequestNeverFormed?.let { neverFormed ->
                AppLog.i("WifiDirectManager: Skipping the $bandLabel band request: earlier in this run it was $neverFormed. Using standard createGroup.")
                standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
                return
            }
            // A refusal stands while the unit's own Wi-Fi stays on the channel it happened on. A
            // new channel, or leaving that network, is a reason to ask again.
            val stationMhz = stationMhzNow()
            val refusedAt = bandRefusedAtStationMhz
            if (NativeBandFailurePolicy.stillRefused(refusedAt, stationMhz)) {
                AppLog.i("WifiDirectManager: Skipping the $bandLabel request: this unit refused it earlier in this run with its own Wi-Fi ${describeStation(stationMhz)}, and that has not changed. Letting the unit choose the band.")
                createAnyBandGroup(mgr, ch, 0)
                return
            } else if (refusedAt != null) {
                bandRefusedAtStationMhz = null
                AppLog.i("WifiDirectManager: This unit's own Wi-Fi is now ${describeStation(stationMhz)} (it was ${describeStation(refusedAt)} when the $bandLabel request was refused); asking for $bandLabel again.")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                // Builder.build() requires networkName+passphrase (or a peer address) or it
                // throws IllegalStateException — onGroupInfoAvailable() reads the real values
                // back afterwards, same as the standard-fallback path.
                val preferredFrequency = try {
                    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
                        as android.net.wifi.WifiManager
                    val info = wifi.connectionInfo
                    NativeGroupFrequencyPolicy.preferredFrequency(
                        info?.frequency ?: 0,
                        info?.supplicantState == android.net.wifi.SupplicantState.COMPLETED,
                        force24, retryCount, nativeRecreateCount
                    )
                } catch (e: Exception) {
                    AppLog.d("WifiDirectManager: Station channel unavailable: ${e.message}")
                    0
                }
                val builder = WifiP2pConfig.Builder()
                if (preferredFrequency > 0) {
                    builder.setGroupOperatingFrequency(preferredFrequency)
                    AppLog.i("WifiDirectManager: Prefer station channel $preferredFrequency MHz for Native AA; retries use band selection.")
                } else {
                    builder.setGroupOperatingBand(
                        if (band == NativeGroupBandPolicy.Band.GHZ_2_4) WifiP2pConfig.GROUP_OWNER_BAND_2GHZ
                        else WifiP2pConfig.GROUP_OWNER_BAND_5GHZ
                    )
                }
                // Kept in a local rather than read back from the config: WifiP2pConfig.getNetworkName()
                // only exists from Android 11, and calling it on Android 10 throws NoSuchMethodError
                // after the builder (Android 10 API) has already succeeded. That made every 5 GHz
                // request on Android 10 head units fall back to a 2.4 GHz standard group.
                //
                // The same name and network key on every drive, as a factory head unit does, so a
                // phone that joined once rejoins it as a known network instead of a new one each
                // time. Made once and kept; made again only when this unit's builder refuses the
                // saved pair. A second refusal is the builder's, not the pair's, and goes to the
                // catch below as before.
                var networkName = stableNetworkName()
                try {
                    builder.setNetworkName(networkName).setPassphrase(stableNetworkKey())
                } catch (e: IllegalArgumentException) {
                    AppLog.w("WifiDirectManager: This unit refused the saved Wi-Fi Direct name or network key (${e.javaClass.simpleName}); making a new pair and keeping that instead.")
                    forgetStableIdentity()
                    networkName = stableNetworkName()
                    builder.setNetworkName(networkName).setPassphrase(stableNetworkKey())
                }
                val config = builder.build()

                // Recorded here and not before the gate: this is the only branch that asks for a
                // band, so it is the only one whose answer can be mismatched. Below Q the request
                // does not exist and standardCreateGroup leaves the field UNSPECIFIED.
                nativeRequestedBand = band
                AppLog.i("WifiDirectManager: Requesting Native AA P2P group on $bandLabel band.${if (force24) " Forced by debug setting." else ""}")
                sessionOwnership.expect(networkName)
                ownershipPrefs.edit().putString("network_name", networkName).apply()
                beginCreateAttempt()
                val askedAt = SystemClock.elapsedRealtime()
                mgr.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (!sessionOwnership.created(gen)) return
                        AppLog.i("WifiDirectManager: $bandLabel createGroup SUCCESS!")
                        nativeGroupCreationMode =
                            if (force24) NATIVE_GROUP_MODE_24GHZ_FORCED else NATIVE_GROUP_MODE_5GHZ_REQUESTED
                        isGroupOwner = true
                        armFormationTimeout(if (force24) CreateKind.SYSTEM_NAMED else CreateKind.BAND_REQUEST)
                        postSessionDelayed({
                            mgr.requestConnectionInfo(ch, this@WifiDirectManager)
                            mgr.requestGroupInfo(ch, this@WifiDirectManager)
                        }, 1000L)
                    }
                    override fun onFailure(reason: Int) {
                        if (supersededByStop(gen, "native create result")) return
                        val reasonStr = getP2pErrorString(reason)
                        val tookMs = SystemClock.elapsedRealtime() - askedAt
                        // BUSY is worth waiting out. Anything else is the unit refusing the request
                        // itself, which it does the same way every time: one more try, not four.
                        val retryIn = NativeBandFailurePolicy.retryDelayMs(reason, retryCount, MAX_NATIVE_5GHZ_CREATE_RETRIES)
                        if (retryIn != null) {
                            AppLog.w("WifiDirectManager: $bandLabel createGroup failed after ${tookMs}ms ($reasonStr), removing group and retrying $bandLabel in ${retryIn / 1000}s (retry ${retryCount + 1})...")
                            removeOwnedGroup(mgr, ch, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() { postSessionDelayed({ createQuietGroup(retryCount + 1) }, retryIn) }
                                override fun onFailure(r: Int) { postSessionDelayed({ createQuietGroup(retryCount + 1) }, retryIn) }
                            })
                        } else {
                            val stationMhz = stationMhzNow()
                            if (!force24 && NativeBandFailurePolicy.remembers(reason)) bandRefusedAtStationMhz = stationMhz
                            AppLog.w("WifiDirectManager: This unit will not make a $bandLabel group now ($reasonStr after ${tookMs}ms, ${retryCount + 1} tries) with its own Wi-Fi ${describeStation(stationMhz)}. " +
                                (if (stationMhz in 1..4000) "A radio that can hold one channel at a time has to put the group on the channel its own Wi-Fi uses. " else "") +
                                "Letting the unit choose the band; $bandLabel is asked for again when its own Wi-Fi changes channel.")
                            createAnyBandGroup(mgr, ch, 0)
                        }
                    }
                })
                return
            } catch (t: Throwable) {
                val deterministic = t is IllegalArgumentException || t is IllegalStateException ||
                    t is UnsupportedOperationException || t is SecurityException || t is LinkageError
                if (deterministic) {
                    bandRequestRejected = "${t.javaClass.simpleName}: ${t.message}"
                    AppLog.e("WifiDirectManager: $bandLabel createGroup was rejected before any async result. This kind of failure repeats on every retry, so falling back to standard now and for the rest of this run.", t)
                    standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
                    return
                }
                if (retryCount < MAX_NATIVE_5GHZ_CREATE_RETRIES) {
                    AppLog.e("WifiDirectManager: $bandLabel createGroup crashed before async result. Retrying $bandLabel.", t)
                    postSessionDelayed({ createQuietGroup(retryCount + 1) }, 2000L)
                    return
                }
                AppLog.e("WifiDirectManager: 5GHz createGroup crashed and retries are exhausted. Falling back to standard.", t)
                standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
                return
            }
        }

        // Below Q there is no band request, so the driver picks the channel unless it is given a
        // frequency list. This has to happen before createGroup: the platform only accepts a channel
        // change while no group exists, and drops it silently afterwards.
        val operatingChannel = P2pOperatingChannelPolicy.operatingChannel(
            sdkInt = Build.VERSION.SDK_INT,
            requestFiveGhz = appSettings.p2pLegacyFiveGhz && !force24,
            useUpperBand = appSettings.p2pLegacyFiveGhzUpperBand,
        )
        if (operatingChannel == P2pOperatingChannelPolicy.CHANNEL_UNRESTRICTED) {
            AppLog.i("WifiDirectManager: 5GHz P2P group request requires Android 10+. Using standard createGroup.")
            standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_LEGACY)
            return
        }

        val frequency = P2pOperatingChannelPolicy.frequencyMhzFor(operatingChannel)
        AppLog.i(
            "WifiDirectManager: no band request below Android 10, so asking for operating channel " +
                "$operatingChannel ($frequency MHz) instead. The group cannot be told which band to " +
                "use here; this restricts which frequencies it may pick."
        )
        WifiP2pChannelCompat.setOperatingChannel(mgr, ch, operatingChannel) { applied, detail ->
            legacyChannelRestrictionApplied = applied
            if (applied) {
                AppLog.i("WifiDirectManager: operating channel $operatingChannel ($frequency MHz) $detail.")
            } else {
                AppLog.w(
                    "WifiDirectManager: this unit would not take an operating channel ($detail), so " +
                        "the group's band stays the driver's choice, as it was before."
                )
            }
            standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_LEGACY)
        }
    }

    /** The channel this unit's own Wi-Fi is joined on, or 0 when it is not joined to a network. */
    private fun stationMhzNow(): Int = try {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        @Suppress("DEPRECATION")
        val info = wifi.connectionInfo
        if (info != null && info.supplicantState == android.net.wifi.SupplicantState.COMPLETED) info.frequency.coerceAtLeast(0) else 0
    } catch (e: Exception) {
        0
    }

    private fun describeStation(mhz: Int): String = when {
        mhz <= 0 -> "not joined to a network"
        mhz <= 4000 -> "on $mhz MHz (2.4 GHz)"
        else -> "on $mhz MHz (5 GHz)"
    }

    private fun describeGroupBand(group: android.net.wifi.p2p.WifiP2pGroup): String {
        val mhz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiDirectCompat.getGroupFrequency(group) else 0
        return when {
            mhz <= 0 -> "band unknown"
            mhz <= 4000 -> "$mhz MHz, 2.4 GHz"
            else -> "$mhz MHz, 5 GHz"
        }
    }

    /**
     * The fallback when the unit refuses the band request: our own name and key again, with the band
     * left to the unit, which then shares the channel its own Wi-Fi is on.
     *
     * The system-named request ([standardCreateGroup]) did this job before BLYD 1.0.6. Its group
     * carries a name this app cannot choose, and one it leaves behind is told from another app's
     * only by a name saved in this app's own data. It stays as the last resort, for a unit that will
     * not take a name and key at all: then this costs one refused request, a few milliseconds.
     */
    @SuppressLint("MissingPermission")
    private fun createAnyBandGroup(mgr: WifiP2pManager, ch: WifiP2pManager.Channel, retryCount: Int) {
        val gen = generation
        if (supersededByStop(gen, "any-band create")) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
            return
        }
        anyBandConfigUnusable?.let { why ->
            AppLog.i("WifiDirectManager: Using the system-named group request: earlier in this run this unit $why.")
            standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
            return
        }
        try {
            val networkName = stableNetworkName()
            val config = WifiP2pConfig.Builder()
                .setNetworkName(networkName)
                .setPassphrase(stableNetworkKey())
                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                .build()
            // Nobody chose a band, so the group cannot come up on the wrong one.
            nativeRequestedBand = NativeGroupBandPolicy.Band.UNSPECIFIED
            sessionOwnership.expect(networkName)
            ownershipPrefs.edit().putString("network_name", networkName).apply()
            beginCreateAttempt()
            val askedAt = SystemClock.elapsedRealtime()
            AppLog.i("WifiDirectManager: Requesting the Native AA P2P group with our own name and the band left to this unit.")
            mgr.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (!sessionOwnership.created(gen)) return
                    AppLog.i("WifiDirectManager: Any-band createGroup SUCCESS!")
                    nativeGroupCreationMode = NATIVE_GROUP_MODE_ANY_BAND
                    isGroupOwner = true
                    armFormationTimeout(CreateKind.ANY_BAND_CONFIG)
                    postSessionDelayed({
                        mgr.requestConnectionInfo(ch, this@WifiDirectManager)
                        mgr.requestGroupInfo(ch, this@WifiDirectManager)
                    }, 1000L)
                }
                override fun onFailure(reason: Int) {
                    if (supersededByStop(gen, "any-band create result")) return
                    val reasonStr = getP2pErrorString(reason)
                    val tookMs = SystemClock.elapsedRealtime() - askedAt
                    if (reason == NativeBandFailurePolicy.REASON_BUSY && retryCount < MAX_NATIVE_STANDARD_CREATE_RETRIES) {
                        AppLog.w("WifiDirectManager: any-band createGroup failed ($reasonStr), removing group and retrying in 2s...")
                        removeOwnedGroup(mgr, ch, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() { postSessionDelayed({ createAnyBandGroup(mgr, ch, retryCount + 1) }, 2000L) }
                            override fun onFailure(r: Int) { postSessionDelayed({ createAnyBandGroup(mgr, ch, retryCount + 1) }, 2000L) }
                        })
                    } else {
                        if (reason != NativeBandFailurePolicy.REASON_BUSY) {
                            anyBandConfigUnusable = "refused a group with our own name on any band ($reasonStr)"
                        }
                        AppLog.w("WifiDirectManager: This unit refused a group with our own name on any band ($reasonStr after ${tookMs}ms). Using the system-named group request.")
                        standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
                    }
                }
            })
        } catch (t: Throwable) {
            anyBandConfigUnusable = "could not build a group request with our own name (${t.javaClass.simpleName})"
            AppLog.w("WifiDirectManager: The any-band group request could not be made (${t.javaClass.simpleName}: ${t.message}). Using the system-named group request.")
            standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
        }
    }

    /**
     * Takes over [group] when it is one nobody is using ([P2pIdleGroupTakeover]). From here on it
     * counts as a group of ours that is on its way out, so the caller's normal removal takes it down
     * and waits for it to go. False when the group is left alone.
     */
    private fun takeOverIfIdle(group: android.net.wifi.p2p.WifiP2pGroup): Boolean {
        val now = SystemClock.elapsedRealtime()
        while (idleTakeovers.isNotEmpty() && now - idleTakeovers.first() > P2pIdleGroupTakeover.WINDOW_MS) {
            idleTakeovers.removeFirst()
        }
        val clients = group.clientList?.size ?: 0
        if (!P2pIdleGroupTakeover.allowed(
                routeWanted = sessionOwnership.requested && isNativeAaMode(),
                thisUnitOwnsGroup = group.isGroupOwner,
                clients = clients,
                takeoversInWindow = idleTakeovers.size,
                carPlayAppInstalled = InstalledPhoneLinkApps.isInstalled(context, InstalledPhoneLinkApps.DIPLAY),
                userJustAsked = userJustAsked(now),
            )) return false
        idleTakeovers.addLast(now)
        sessionOwnership.adopt(group.networkName)
        AppLog.w("WifiDirectManager: A Wi-Fi Direct group this run of BLYD did not make is up on this unit with no device connected (${describeGroupBand(group)}). " +
            "Nobody is using it, so it is removed and BLYD makes its own " +
            "(takeover ${idleTakeovers.size} of at most ${P2pIdleGroupTakeover.MAX_PER_WINDOW} in ${P2pIdleGroupTakeover.WINDOW_MS / 60_000} min).")
        return true
    }

    private fun generateP2pNetworkName(): String {
        val code = (('A'..'Z') + ('0'..'9')).let { pool -> "${pool.random()}${pool.random()}" }
        return P2pNetworkName.build(code, AapService.wifiDirectName.value)
    }

    private fun generateP2pPassphrase(): String {
        val pool = ('A'..'Z') + ('a'..'z') + ('0'..'9')
        return (1..12).map { pool.random() }.joinToString("")
    }

    /**
     * This unit's own DIRECT-xy-… name: made once by [P2pNetworkName.build] and then reused on every
     * drive, as a factory head unit does. A new name per group made the phone treat each drive (and
     * each recreate) as a network it had never seen. Kept in its own preferences file, not Settings.
     */
    private fun stableNetworkName(): String {
        identityPrefs.getString(IDENTITY_NAME, null)
            ?.takeIf { P2pNetworkName.isReusable(it) }
            ?.let { return it }
        val made = generateP2pNetworkName()
        identityPrefs.edit().putString(IDENTITY_NAME, made).apply()
        AppLog.i("WifiDirectManager: Made this unit's Wi-Fi Direct network name and network key; both are kept for later drives. SSID=$made")
        return made
    }

    /** The network key that goes with [stableNetworkName], made once and kept the same way. */
    private fun stableNetworkKey(): String {
        identityPrefs.getString(IDENTITY_KEY, null)
            ?.takeIf { P2pNetworkName.isReusableKey(it) }
            ?.let { return it }
        val made = generateP2pPassphrase()
        identityPrefs.edit().putString(IDENTITY_KEY, made).apply()
        return made
    }

    /** Only for a pair this unit's builder refused; the next create makes and keeps a new one. */
    private fun forgetStableIdentity() {
        identityPrefs.edit().remove(IDENTITY_NAME).remove(IDENTITY_KEY).apply()
    }

    private fun getP2pErrorString(reason: Int): String {
        return when(reason) {
            0 -> "ERROR (Internal Error)"
            1 -> "P2P_UNSUPPORTED"
            2 -> "BUSY (System is busy, retry needed)"
            else -> "UNKNOWN ($reason)"
        }
    }

    @SuppressLint("MissingPermission")
    private fun standardCreateGroup(mgr: WifiP2pManager, ch: WifiP2pManager.Channel, retryCount: Int, groupMode: String) {
        val gen = generation
        if (supersededByStop(gen, "standard create")) return
        sessionOwnership.expectSystemName()
        beginCreateAttempt()
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (!sessionOwnership.created(gen)) return
                mgr.requestGroupInfo(ch, this@WifiDirectManager)
                AppLog.i("WifiDirectManager: Standard createGroup SUCCESS!")
                nativeGroupCreationMode = groupMode
                // The platform chose the band here, so there is no mismatch to correct.
                nativeRequestedBand = NativeGroupBandPolicy.Band.UNSPECIFIED
                isGroupOwner = true
                armFormationTimeout(CreateKind.SYSTEM_NAMED)
                // The restriction is a whitelist of one frequency and it applies to the whole P2P
                // interface, not just to group creation - while it stands, the 2.4 GHz social
                // channels are banned and discovery cannot run. The group keeps the channel it was
                // formed on, so the restriction has done its work and must come off now.
                releaseLegacyChannelRestriction(mgr, ch)
                postSessionDelayed({
                    mgr.requestConnectionInfo(ch, this@WifiDirectManager)
                    mgr.requestGroupInfo(ch, this@WifiDirectManager)
                }, 1000L)
            }
            override fun onFailure(reason: Int) {
                if (supersededByStop(gen, "create result")) return
                val reasonStr = getP2pErrorString(reason)
                if (reason == 2 && retryCount < MAX_NATIVE_STANDARD_CREATE_RETRIES) {
                    AppLog.w("WifiDirectManager: standard createGroup failed ($reasonStr), removing group and retrying standard in 2s...")
                    removeOwnedGroup(mgr, ch, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { postSessionDelayed({ standardCreateGroup(mgr, ch, retryCount + 1, groupMode) }, 2000L) }
                        override fun onFailure(r: Int) { postSessionDelayed({ standardCreateGroup(mgr, ch, retryCount + 1, groupMode) }, 2000L) }
                    })
                } else if (legacyChannelRestrictionApplied && !legacyChannelFallbackUsed) {
                    // The restriction is a frequency list, so a unit whose P2P firmware cannot host a
                    // group owner on that band has nowhere legal to put one and fails outright rather
                    // than landing on 2.4 GHz. Give the list back and let it choose, once.
                    legacyChannelFallbackUsed = true
                    AppLog.w(
                        "WifiDirectManager: no group formed while the 5 GHz operating channel was " +
                            "requested ($reasonStr). Clearing the restriction and letting this unit " +
                            "pick its own channel - it cannot host a group owner on that band."
                    )
                    WifiP2pChannelCompat.clearOperatingChannel(mgr, ch) { _, detail ->
                        legacyChannelRestrictionApplied = false
                        AppLog.i("WifiDirectManager: operating channel restriction cleared ($detail).")
                        standardCreateGroup(mgr, ch, 0, groupMode)
                    }
                } else {
                    AppLog.e("WifiDirectManager: createQuietGroup failed completely! Reason: $reasonStr")
                    groupCreationFailedCompletely()
                }
            }
        })
    }

    /**
     * Gives the frequency list back once the group exists.
     *
     * Not tidiness: the restriction bans every frequency except the one it names, including the
     * 2.4 GHz social channels discovery runs on, and it is state in the supplicant that outlives
     * this app. A group that has already formed keeps its channel, so nothing is lost by clearing.
     */
    private fun releaseLegacyChannelRestriction(mgr: WifiP2pManager, ch: WifiP2pManager.Channel) {
        if (!legacyChannelRestrictionApplied) return
        legacyChannelRestrictionApplied = false
        WifiP2pChannelCompat.clearOperatingChannel(mgr, ch) { applied, detail ->
            if (applied) {
                AppLog.i("WifiDirectManager: operating channel restriction released; discovery can use the social channels again.")
            } else {
                AppLog.w(
                    "WifiDirectManager: could not release the operating channel restriction ($detail). " +
                        "Peer discovery may stay crippled until WiFi is restarted."
                )
            }
        }
    }

    private fun isNativeAaMode(): Boolean {
        return com.andrerinas.openheadunit.App.provide(context).settings.wifiConnectionMode == 3
    }

    private fun shouldRetryNativeGroupFor5Ghz(frequency: Int): Boolean =
        NativeGroupBandPolicy.shouldRetryFor5Ghz(
            requested = nativeRequestedBand,
            frequencyMhz = frequency,
            retriesSoFar = native5GhzBandMismatchRetries,
            maxRetries = MAX_NATIVE_5GHZ_BAND_MISMATCH_RETRIES,
        )

    @SuppressLint("MissingPermission")
    private fun removeGroupAndRetryNative5Ghz() {
        val mgr = manager ?: return
        val ch = channel ?: return
        // The next createGroup() call generates a brand-new GO interface with a new random
        // MAC — a cached BSSID from the group we're tearing down is now stale and must never
        // be delivered for the new one.
        lastKnownBssid = null
        // The group this replaces is gone; any credential delivery still waiting on it describes a
        // network that will not exist by the time it lands.
        credentialsEpoch++
        beginGroupReplacement()
        val gen = generation
        removeOwnedGroup(mgr, ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (supersededByStop(gen, "5GHz band-mismatch retry")) return
                delayedCreateQuietGroup(0)
            }
            override fun onFailure(reason: Int) {
                AppLog.w("WifiDirectManager: removeGroup before 5GHz band-mismatch retry failed: ${getP2pErrorString(reason)}")
                if (supersededByStop(gen, "5GHz band-mismatch retry")) return
                delayedCreateQuietGroup(0)
            }
        })
    }

    /**
     * Tear down any current P2P group and create a fresh native quiet-host group.
     * [forceStandard] skips the 5GHz attempt, for phones that can't join a 5GHz group owner.
     *
     * Used to also call deletePersistentGroup() here, as the Helper mode path does, but on-device
     * that is rejected for every netId — likely a permission this app lacks. Dropped.
     */
    @SuppressLint("MissingPermission")
    private fun recreateNativeGroup(forceStandard: Boolean) {
        val mgr = manager ?: return
        val ch = channel ?: return
        lastKnownBssid = null
        // Let an in-progress credential wait pick up the fresh group's creds, not stale ones.
        credentialsEpoch++
        onNativeGroupInvalidated?.invoke()
        beginGroupReplacement()
        val gen = generation
        val createFresh = {
            // The removeGroup below is the teardown a user exit relies on. If stop() ran while it was
            // in flight, recreating here puts a group back up that nothing is managing and that the
            // phone will keep trying to join - the opposite of what the exit asked for.
            if (supersededByStop(gen, "Native AA group recreate")) Unit
            else if (forceStandard) standardCreateGroup(mgr, ch, 0, NATIVE_GROUP_MODE_STANDARD_FALLBACK)
            else delayedCreateQuietGroup(0)
        }
        removeOwnedGroup(mgr, ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { createFresh() }
            override fun onFailure(reason: Int) {
                AppLog.d("WifiDirectManager: Native AA removeGroup before recreate failed (reason=${getP2pErrorString(reason)}); expected if no group existed")
                createFresh()
            }
        })
    }

    /** Recover a native quiet-host group when the phone never joins: recreate a fresh one, and
     *  after a couple of tries drop the forced 5GHz band. Bounded by [MAX_NATIVE_JOIN_RECREATES]. */
    private fun recoverNativeGroup(reason: String) {
        cancelNativeJoinWatchdog()
        if (isClientConnected) return
        if (isNativeSessionConnected?.invoke() == true) {
            AppLog.i("WifiDirectManager: recoverNativeGroup() called but a session is already connected — not tearing down a working connection.")
            nativeRecreateCount = 0
            return
        }
        if (nativeRecreateCount >= MAX_NATIVE_JOIN_RECREATES) {
            AppLog.w("WifiDirectManager: Native AA — phone still not connected after $nativeRecreateCount recreations ($reason); giving up until the next start.")
            return
        }
        nativeRecreateCount++
        val forceStandard = nativeRecreateCount >= NATIVE_FORCE_STANDARD_AFTER
        AppLog.w("WifiDirectManager: Native AA recovery ($reason): recreate attempt $nativeRecreateCount/$MAX_NATIVE_JOIN_RECREATES${if (forceStandard) ", forcing 2.4GHz" else ""}.")
        recreateNativeGroup(forceStandard)
    }

    /** (Re)arm the native join watchdog; no-op unless we are a native-mode group owner with no
     *  client yet. */
    /**
     * Arms the join watchdog, at most once per group.
     *
     * [groupSsid] identifies the group this is being armed for. `onGroupInfoAvailable` fires three or
     * four times per group and once more for every CONNECTION_CHANGED, and re-arming pushed the
     * deadline out by the full timeout each time - so a phone retrying its join at any cadence faster
     * than the timeout starved the watchdog indefinitely and the bounded recovery it exists to run
     * never ran. Pass null where the re-arm is a real state change (a client leaving, WiFi coming
     * back), which resets the identity and lets the next group arm afresh.
     */
    private fun armNativeJoinWatchdog(groupSsid: String? = null) {
        if (groupSsid != null && groupSsid == nativeJoinWatchdogSsid) return
        nativeJoinWatchdogSsid = groupSsid
        handler.removeCallbacks(nativeJoinWatchdog)
        // A new wait: a new group, a client that left, or WiFi coming back.
        nativeJoinWatchStartedAt = android.os.SystemClock.elapsedRealtime()
        nativeJoinWaitLogged = false
        if (isNativeAaMode() && isGroupOwner && !isClientConnected && isNativeSessionConnected?.invoke() != true) {
            handler.postDelayed(nativeJoinWatchdog, NATIVE_JOIN_TIMEOUT_MS)
        }
    }

    private fun cancelNativeJoinWatchdog() {
        handler.removeCallbacks(nativeJoinWatchdog)
    }

    private fun notifyNativeGroupStarted(ssid: String, frequency: Int, band: String) {
        val frequencyText = if (frequency > 0) "$frequency MHz" else "frequency unknown"
        val message = "Native AA WiFi Direct: $band ($frequencyText), $nativeGroupCreationMode"
        if (message == lastNativeGroupStatusMessage) return

        lastNativeGroupStatusMessage = message
        AppLog.i("WifiDirectManager: $message, SSID=$ssid")
        showToast(message)
    }

    private fun showToast(message: String) {
        handler.post {
            ToastUtils.showToast(context, message, Toast.LENGTH_LONG)
        }
    }

    /** Right before each createGroup call: a create is pending again, and any removal is over. */
    private fun beginCreateAttempt() {
        isGroupCreatingOrCreated = true
        ownRemovalStartedAt = 0L
        createAttemptSerial++
        acceptedOwnNameCreate = null
    }

    /**
     * A new group is on its way to replace the current one. The current one stops counting as up -
     * so its CONNECTION_CHANGED is not mistaken for an outside removal - and the per-group "said once"
     * state starts over, because the replacement now has the same SSID: keyed on the SSID alone, the
     * join watchdog would never arm again after a recreate.
     */
    private fun beginGroupReplacement() {
        ownGroupUp = false
        isGroupCreatingOrCreated = true
        formationCheck++
        acceptedOwnNameCreate = null
        nativeJoinWatchdogSsid = null
        lastUnfriendlyChannelSsid = null
        lastCoexistenceSsid = null
        lastFrequencyUnreadableSsid = null
    }

    /** Called for every group-info callback of our current group once it is the one we keep. */
    private fun markOwnGroupUp() {
        if (!ownGroupUp) {
            ownGroupUpAt = SystemClock.elapsedRealtime()
            ownGroupHadClient = false
        }
        ownGroupUp = true
        groupCreatingSince = 0L
        acceptedOwnNameCreate = null
        if (isClientConnected) ownGroupHadClient = true
        foreignToastShown = false
        WirelessStatus.clear(WirelessStatus.Problem.WIFI_DIRECT_OTHER_APP)
        WirelessStatus.clear(WirelessStatus.Problem.WIFI_DIRECT_CREATE_FAILED)
    }

    /** Every retry and fallback is spent and no group exists. */
    private fun groupCreationFailedCompletely() {
        isGroupCreatingOrCreated = false
        WirelessStatus.report(WirelessStatus.Problem.WIFI_DIRECT_CREATE_FAILED)
    }

    /**
     * Gives an accepted create [GROUP_FORMATION_TIMEOUT_MS] to produce a group of ours.
     *
     * createGroup's onSuccess means the request was taken, not that a group formed. A driver that
     * will not open the requested channel says yes and then does nothing, and nothing else noticed:
     * the create stayed "pending" for good and every later start returned at its guard.
     */
    private fun armFormationTimeout(kind: CreateKind) {
        acceptedOwnNameCreate = kind.takeIf { it != CreateKind.SYSTEM_NAMED }
        val check = ++formationCheck
        postSessionDelayed({
            if (check == formationCheck && !ownGroupUp && isNativeAaMode()) onGroupNeverFormed(kind)
        }, GROUP_FORMATION_TIMEOUT_MS)
    }

    private fun onGroupNeverFormed(kind: CreateKind) {
        val seconds = GROUP_FORMATION_TIMEOUT_MS / 1000
        if (kind == CreateKind.BAND_REQUEST) {
            bandRequestNeverFormed = "accepted but produced no group within ${seconds}s"
            AppLog.w("WifiDirectManager: The 5GHz group request was accepted but no group appeared within ${seconds}s; this unit's driver likely will not open that channel. Using the standard group request from now on in this run.")
            recreateNativeGroup(forceStandard = true)
        } else if (kind == CreateKind.ANY_BAND_CONFIG) {
            anyBandConfigUnusable = "accepted a group with our own name on any band and never formed it"
            AppLog.w("WifiDirectManager: The any-band group request was accepted but no group appeared within ${seconds}s. Using the system-named group request from now on in this run.")
            recreateNativeGroup(forceStandard = true)
        } else if (!standardFormationRetried) {
            standardFormationRetried = true
            AppLog.w("WifiDirectManager: The standard group request was accepted but no group appeared within ${seconds}s. Trying it once more.")
            recreateNativeGroup(forceStandard = true)
        } else {
            AppLog.e("WifiDirectManager: No Wi-Fi Direct group appeared after the standard request either. Giving up until the next start.")
            groupCreationFailedCompletely()
        }
    }

    /**
     * Our group went away and this app did not remove it: the system dropped it, or another app took
     * the radio. Nothing used to notice. The flags were cleared and the handshake went on handing
     * phones the dead group's name and BSSID.
     */
    private fun onOwnGroupRemovedElsewhere(hadClient: Boolean) {
        if (!isNativeAaMode()) return
        AppLog.w("WifiDirectManager: Our Wi-Fi Direct group went down without this app removing it. Its details are withdrawn from the handshake and a new group will be made. SSID=${sessionOwnership.networkName}")
        credentialsEpoch++
        onNativeGroupInvalidated?.invoke()
        lastKnownBssid = null
        isGroupOwner = false
        // A group that had been working starts a fresh count. One that is killed every few seconds
        // keeps its count, or a reset on each formation would recreate it forever.
        if (P2pGroupRepair.groupWasStable(SystemClock.elapsedRealtime() - ownGroupUpAt, hadClient)) {
            externalRepairAttempts = 0
        }
        val delay = P2pGroupRepair.delayMs(externalRepairAttempts)
        if (delay == null) {
            AppLog.w("WifiDirectManager: Our group has been removed from outside $externalRepairAttempts times in a row; not recreating it on our own again. A phone asking for details over Bluetooth still starts a new one.")
            return
        }
        // Debounced: a later loss replaces a repair still waiting.
        val check = ++externalRepairCheck
        AppLog.i("WifiDirectManager: Recreating the group in ${delay / 1000}s (repair ${externalRepairAttempts + 1}/${P2pGroupRepair.MAX_ATTEMPTS}).")
        postSessionDelayed({ if (check == externalRepairCheck) runExternalRepair() }, delay)
    }

    private fun runExternalRepair() {
        if (!isNativeAaMode()) return
        if (App.provide(context).commManager.isBusy || isNativeSessionConnected?.invoke() == true) {
            AppLog.i("WifiDirectManager: A session is connected or connecting; not recreating the Wi-Fi Direct group under it.")
            return
        }
        // A credential refresh may already have started one.
        if (isGroupCreatingOrCreated) return
        externalRepairAttempts++
        startNativeAaQuietHost()
    }

    private fun logRemovalInProgress(name: String?) {
        val key = "$name|$ownRemovalStartedAt|$createAttemptSerial"
        if (key == lastRemovalInProgressLog) return
        lastRemovalInProgressLog = key
        AppLog.i("WifiDirectManager: An earlier group of ours is being removed; not handing it to a phone. SSID=$name")
    }

    private val macRegex = Regex("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$")
    private val maskedMacs = setOf("00:00:00:00:00:00", "02:00:00:00:00:00")

    /**
     * Last-resort BSSID lookup: reflect over every declared field (including inherited ones) of
     * the WifiP2pGroup and its owner WifiP2pDevice, looking for any String that looks like a MAC
     * and isn't one of the known privacy-masked placeholders. Some OEM builds mask the public
     * NetworkInterface/deviceAddress getters but leave other internal fields populated with the
     * real value.
     */
    private fun getMacFromReflection(group: android.net.wifi.p2p.WifiP2pGroup): String? {
        val candidates = listOfNotNull(group, group.owner)
        for (obj in candidates) {
            var klass: Class<*>? = obj.javaClass
            while (klass != null) {
                for (field in klass.declaredFields) {
                    try {
                        field.isAccessible = true
                        val value = field.get(obj) as? String ?: continue
                        if (macRegex.matches(value) && value !in maskedMacs) {
                            AppLog.d("WifiDirectManager: getMacFromReflection found candidate in ${klass.simpleName}.${field.name}: $value")
                            return value
                        }
                    } catch (e: Exception) {
                        // Ignore inaccessible/incompatible fields and keep scanning.
                    }
                }
                klass = klass.superclass
            }
        }
        return null
    }

    private fun getMacFromShell(iface: String?): String? {
        // Fallback: If iface is null, try to find a p2p interface name
        val targetIface = iface ?: getInterfaceByIp("192.168.49.1") ?: discoveredInterface

        if (targetIface != null) {
            // Try reading directly from sysfs
            try {
                val file = java.io.File("/sys/class/net/$targetIface/address")
                if (file.exists()) {
                    val mac = file.readText().trim().lowercase()
                    if (mac.isNotEmpty() && mac != "00:00:00:00:00:00" && mac != "02:00:00:00:00:00") {
                        AppLog.i("WifiDirectManager: MAC retrieved via sysfs ($targetIface): $mac")
                        return mac
                    }
                }
            } catch (e: Exception) {}

            // Try ip link
            try {
                val process = Runtime.getRuntime().exec("ip link show $targetIface")
                val reader = process.inputStream.bufferedReader()
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val match = Regex("link/ether (([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2})").find(line ?: "")
                    if (match != null) {
                        val mac = match.groupValues[1].lowercase()
                        if (mac != "00:00:00:00:00:00" && mac != "02:00:00:00:00:00") return mac
                    }
                }
            } catch (e: Exception) {}
        }

        // LAST RESORT: Scan ALL interfaces in sysfs for anything that looks like P2P
        AppLog.i("WifiDirectManager: getMacFromShell: Target failed, scanning ALL interfaces in sysfs...")
        try {
            val netDir = java.io.File("/sys/class/net")
            val interfaces = netDir.listFiles()
            if (interfaces != null) {
                for (dir in interfaces) {
                    val name = dir.name.lowercase()
                    if (name.contains("p2p") || name.contains("wlan") || name.contains("ap")) {
                        val addrFile = java.io.File(dir, "address")
                        if (addrFile.exists()) {
                            val mac = addrFile.readText().trim().lowercase()
                            if (mac.isNotEmpty() && mac != "00:00:00:00:00:00" && mac != "02:00:00:00:00:00") {
                                AppLog.i("WifiDirectManager: Last resort MAC found on ${dir.name}: $mac")
                                return mac
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {}

        return null
    }

    private fun postSessionDelayed(action: Runnable, delayMillis: Long) {
        val gen = generation
        handler.postDelayed({ if (sessionOwnership.current(gen)) action.run() }, delayMillis)
    }

    private fun foreignGroupDetected(group: android.net.wifi.p2p.WifiP2pGroup? = null) {
        if (!sessionOwnership.requested) {
            // Only stop()'s own final removal gets here. The session is already over, so there is
            // nothing to cancel and nobody to tell.
            AppLog.i("WifiDirectManager: Another app's Wi-Fi Direct group is up; this session has already stopped, so it is left alone.")
            return
        }
        // Invalidate delayed creates and credential delivery already queued for this attempt.
        sessionOwnership.stop()
        stoppedByForeign = true
        lastForeignAttemptAt = SystemClock.elapsedRealtime()
        foreignWaitLogged = false
        credentialsEpoch++
        handler.removeCallbacksAndMessages(null)
        onNativeGroupInvalidated?.invoke()
        isGroupOwner = false
        isConnected = false
        isGroupCreatingOrCreated = false
        ownRemovalStartedAt = 0L
        checkGroupAndCreateInFlight = false
        handler.removeCallbacks(discoveryRunnable)
        cancelNativeJoinWatchdog()
        WirelessStatus.report(WirelessStatus.Problem.WIFI_DIRECT_OTHER_APP)
        // What the group looks like, so a report says why it was left alone. An unused one is taken
        // over before this is reached ([takeOverIfIdle]); what gets here is in use or keeps coming back.
        val clients = group?.clientList?.size ?: 0
        val what = when {
            group == null -> ""
            !group.isGroupOwner -> "This unit is joined to another device's group (${describeGroupBand(group)}). "
            clients > 0 -> "Its group has $clients device(s) connected (${describeGroupBand(group)}), so it is in use. "
            idleTakeovers.size >= P2pIdleGroupTakeover.MAX_PER_WINDOW ->
                "Its group has no device connected (${describeGroupBand(group)}) and came back each time BLYD removed it, so the app that owns it is running. "
            InstalledPhoneLinkApps.isInstalled(context, InstalledPhoneLinkApps.DIPLAY) ->
                "Its group has no device connected (${describeGroupBand(group)}), but DiPlay (CarPlay) is installed and may be waiting for an iPhone on it, so it is removed only when Connect is pressed in BLYD. "
            else -> "Its group has no device connected (${describeGroupBand(group)}). "
        }
        // DiAuto, which BLYD comes from, makes a Wi-Fi Direct group when it starts in its wireless
        // mode, so on a car that still has it installed it is the first suspect (1.0.5 report).
        val diAutoInstalled = InstalledPhoneLinkApps.isInstalled(context, InstalledPhoneLinkApps.DIAUTO)
        AppLog.w("WifiDirectManager: Another app owns Wi-Fi Direct; leaving its connection untouched. " + what +
            (if (diAutoInstalled) "DiAuto is installed on this unit and is the likely owner: close it or turn off its wireless mode. "
                else "Close the other phone-link app. ") +
            "Turning the car's Wi-Fi off and on also frees it. A phone asking for details looks again, at most every ${FOREIGN_RETRY_INTERVAL_MS / 1000}s.")
        if (!foreignToastShown) {
            foreignToastShown = true
            showToast(
                if (diAutoInstalled) "Wi-Fi Direct is in use, probably by DiAuto. Close DiAuto, or turn the car's Wi-Fi off and on, then connect BLYD."
                else "Wi-Fi Direct is in use by another app. Close it, or turn the car's Wi-Fi off and on, then connect BLYD."
            )
        }
    }

    /**
     * A removeGroup call acts on the whole radio, even when another app now owns it.
     *
     * Calls back once the group is gone, or after [REMOVAL_WAIT_CAP_MS]. removeGroup answers before
     * the radio has dropped the group: a createGroup sent in that window got BUSY, and a query still
     * returned the old group, which - judged by the newest name alone - looked like another app's
     * and stopped the session. Any group of ours, current or older, is removed and waited out here.
     */
    @SuppressLint("MissingPermission")
    private fun removeOwnedGroup(
        mgr: WifiP2pManager?, ch: WifiP2pManager.Channel?, listener: WifiP2pManager.ActionListener,
    ) {
        if (mgr == null || ch == null) return
        val gen = generation
        // Set before the query, so a group-info callback already queued for this group is not taken
        // for the live one while it goes, and its CONNECTION_CHANGED is not taken for an outside one.
        val startedAt = SystemClock.elapsedRealtime()
        ownRemovalStartedAt = startedAt
        ownGroupUp = false
        mgr.requestGroupInfo(ch) { group ->
            if (gen != generation) return@requestGroupInfo
            if (group == null) {
                ownRemovalStartedAt = 0L
                listener.onSuccess()
                return@requestGroupInfo
            }
            // A legacy group whose create succeeded but whose name no callback has read yet.
            if (group.isGroupOwner) sessionOwnership.observeCreatedGroup(true, group.networkName)
            // Not ours, but nobody is on it: it becomes ours to remove.
            if (!sessionOwnership.owns(group.isGroupOwner, group.networkName)) takeOverIfIdle(group)
            if (sessionOwnership.owns(group.isGroupOwner, group.networkName)) {
                mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (gen == generation) awaitOwnGroupGone(mgr, ch, gen, startedAt, null, listener)
                    }
                    override fun onFailure(reason: Int) {
                        // Often BUSY because an earlier removal of the same group is still running;
                        // waiting it out answers that as well as a second removeGroup would.
                        if (gen == generation) awaitOwnGroupGone(mgr, ch, gen, startedAt, reason, listener)
                    }
                })
            } else {
                // Do not call a retry continuation: it would immediately contend with the owner.
                ownRemovalStartedAt = 0L
                foreignGroupDetected(group)
            }
        }
    }

    /** Polls every [REMOVAL_POLL_MS] until the radio reports no group, then continues [listener]. */
    @SuppressLint("MissingPermission")
    private fun awaitOwnGroupGone(
        mgr: WifiP2pManager, ch: WifiP2pManager.Channel, gen: Int, startedAt: Long,
        failure: Int?, listener: WifiP2pManager.ActionListener,
    ) {
        mgr.requestGroupInfo(ch) { group ->
            if (gen != generation) return@requestGroupInfo
            val waited = SystemClock.elapsedRealtime() - startedAt
            if (group == null) {
                ownRemovalStartedAt = 0L
                if (waited >= 1000L) AppLog.i("WifiDirectManager: Our previous group took ${waited}ms to go after removeGroup.")
                listener.onSuccess()
            } else if (!sessionOwnership.owns(group.isGroupOwner, group.networkName)) {
                // Ours went and another app's came up in its place.
                if (takeOverIfIdle(group)) {
                    mgr.removeGroup(ch, null)
                    handler.postDelayed({
                        if (gen == generation) awaitOwnGroupGone(mgr, ch, gen, startedAt, failure, listener)
                    }, REMOVAL_POLL_MS)
                } else {
                    ownRemovalStartedAt = 0L
                    foreignGroupDetected(group)
                }
            } else if (waited >= REMOVAL_WAIT_CAP_MS) {
                if (ownRemovalStartedAt == startedAt) ownRemovalStartedAt = 0L
                AppLog.w("WifiDirectManager: Our previous group is still up ${waited}ms after removeGroup${if (failure != null) " (which failed: ${getP2pErrorString(failure)})" else ""}; carrying on. SSID=${group.networkName}")
                if (failure == null) listener.onSuccess() else listener.onFailure(failure)
            } else {
                // Not postSessionDelayed: stop()'s own final removal runs after the session ended.
                handler.postDelayed({
                    if (gen == generation) awaitOwnGroupGone(mgr, ch, gen, startedAt, failure, listener)
                }, REMOVAL_POLL_MS)
            }
        }
    }

    fun stop() {
        WifiDirectLink.groupMhz = 0
        AppLog.i("WifiDirectManager: Stopping and cleaning up...")
        sessionOwnership.stop()
        credentialsEpoch++
        isGroupCreatingOrCreated = false
        handler.removeCallbacksAndMessages(null)
        // Both of these guard an operation that is finished the moment we stop, and both used to be
        // cleared only by a posted runnable that the line above just cancelled - so a stop() landing
        // inside either window latched it true for the life of the process. A flag set in only one
        // direction is how a long-lived manager ends up unable to re-arm.
        checkGroupAndCreateInFlight = false
        isClientConnected = false
        nativeGroupCreationMode = NATIVE_GROUP_MODE_UNKNOWN
        native5GhzBandMismatchRetries = 0
        lastUnfriendlyChannelSsid = null
        lastCoexistenceSsid = null
        lastFrequencyUnreadableSsid = null
        nativeJoinWatchdogSsid = null
        nativeRecreateCount = 0
        lastNativeGroupStatusMessage = null
        lastBssidSourceReport = null
        legacyChannelFallbackUsed = false
        ownRemovalStartedAt = 0L
        formationCheck++
        acceptedOwnNameCreate = null
        standardFormationRetried = false
        bandRetryForAttempt = -1
        externalRepairCheck++
        externalRepairAttempts = 0
        // A user stop is not another app: nothing should restart on its behalf.
        stoppedByForeign = false
        foreignToastShown = false
        // They describe a route that is no longer running. Left set, they would sit at the top of
        // the checklist after a switch to the hotspot route, hiding whatever that route reports.
        WirelessStatus.clear(WirelessStatus.Problem.WIFI_DIRECT_OTHER_APP)
        WirelessStatus.clear(WirelessStatus.Problem.WIFI_DIRECT_CREATE_FAILED)
        manager?.let { mgr -> channel?.let { ch -> releaseLegacyChannelRestriction(mgr, ch) } }
        AapService.scanningState.value = false
        try { context.unregisterReceiver(receiver) } catch (e: Exception) {}
        // Follows the receiver rather than outliving it: registerReceiverIfNeeded() is a no-op while
        // this is true, so leaving it set means a restarted manager never hears CONNECTION_CHANGED
        // again - no client-connected state, and a join watchdog that fires on a group the phone has
        // successfully joined.
        isReceiverRegistered = false

        if (sessionOwnership.networkName != null) {
            removeOwnedGroup(manager, channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { AppLog.d("WifiDirectManager: Final group removal success") }
                override fun onFailure(reason: Int) { AppLog.d("WifiDirectManager: Final group removal failed: $reason") }
            })
        }

        isGroupOwner = false
        isConnected = false
    }
}

/**
 * The network name of a group this unit creates with WifiP2pConfig.Builder.
 *
 * setNetworkName() throws IllegalArgumentException for a name over 32 UTF-8 bytes, and
 * createQuietGroup() reads that throw as the device refusing the 5 GHz request, so it stops asking
 * for 5 GHz for the rest of the run. The old filter, isLetterOrDigit(), kept Arabic and CJK letters:
 * 20 of those are 40-60 bytes. A non-ASCII name is also one some phones cannot match, so only
 * A-Z, a-z and 0-9 are kept. Pure so a test can hold it to both limits.
 */
internal object P2pNetworkName {
    private const val MAX_BYTES = 32
    private const val MAX_SUFFIX_CHARS = 20
    const val FALLBACK_SUFFIX = "HeadUnit"

    /** "DIRECT-[code]-[ASCII part of deviceName]", at most 32 UTF-8 bytes. */
    fun build(code: String, deviceName: String?): String {
        val suffix = deviceName
            ?.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
            ?.take(MAX_SUFFIX_CHARS)
            ?.ifEmpty { null } ?: FALLBACK_SUFFIX
        var name = "DIRECT-$code-$suffix"
        while (name.toByteArray(Charsets.UTF_8).size > MAX_BYTES) name = name.dropLast(1)
        return name
    }

    private val reusableName = Regex("^DIRECT-[A-Za-z0-9]{2}-[A-Za-z0-9]+$")

    /** True for a saved name of the shape [build] makes, so it can be offered again unchanged. */
    fun isReusable(name: String?): Boolean =
        name != null && reusableName.matches(name) && name.toByteArray(Charsets.UTF_8).size <= MAX_BYTES

    /** True for a saved network key the builder takes: 8 to 63 ASCII letters and digits. */
    fun isReusableKey(key: String?): Boolean =
        key != null && key.length in 8..63 && key.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
}

/**
 * How WifiDirectManager rebuilds a Native AA group that was removed by someone else: the system, or
 * another app taking the radio. Pure so a test can hold the bounds.
 */
internal object P2pGroupRepair {
    /** Repairs in a row before giving up; a phone's Bluetooth request still starts a group after. */
    const val MAX_ATTEMPTS = 5
    private const val FIRST_DELAY_MS = 3_000L

    /** A group up this long, or one a phone joined, was working: its loss starts a new count. */
    const val STABLE_AFTER_MS = 60_000L

    /** Wait before repair number [attemptsSoFar] + 1: 3, 6, 12, 24, 48 s. Null once all are spent. */
    fun delayMs(attemptsSoFar: Int): Long? =
        if (attemptsSoFar < 0 || attemptsSoFar >= MAX_ATTEMPTS) null else FIRST_DELAY_MS shl attemptsSoFar

    fun groupWasStable(upForMs: Long, hadClient: Boolean): Boolean = hadClient || upForMs >= STABLE_AFTER_MS
}

/**
 * Whether a Wi-Fi Direct group this app did not make may be removed so BLYD can make its own.
 *
 * Before 1.0.6 any group BLYD did not recognise stopped the route with "another app owns Wi-Fi
 * Direct". On a Seal 6 such a group was already up when BLYD was installed and first opened, with
 * nobody connected to it, and nothing short of switching the car's Wi-Fi off and on got rid of it:
 * the system keeps a group alive after the app that made it is gone (updated, removed, killed) as
 * long as any other app holds Wi-Fi Direct open, and the car's own apps always do.
 *
 * A group this unit owns with no device on it serves nobody, so removing it breaks nothing in use.
 * A group with a device on it is in use and is left alone, as before. The count bounds a tug of
 * war with an app that puts its group straight back. Pure so a test can hold the rule.
 */
internal object P2pIdleGroupTakeover {
    const val MAX_PER_WINDOW = 2
    const val WINDOW_MS = 10 * 60_000L
    /** How long a Connect press in BLYD counts as the user asking for Android Auto now. */
    const val USER_ASK_WINDOW_MS = 60_000L

    /**
     * [carPlayAppInstalled]: a CarPlay app (DiPlay) keeps a group up with nobody on it while it
     * waits for an iPhone. Where one is installed, BLYD starting on its own must not take that
     * group away; a Connect press in BLYD ([userJustAsked]) is the user choosing Android Auto.
     */
    fun allowed(
        routeWanted: Boolean, thisUnitOwnsGroup: Boolean, clients: Int, takeoversInWindow: Int,
        carPlayAppInstalled: Boolean = false, userJustAsked: Boolean = false,
    ): Boolean = routeWanted && thisUnitOwnsGroup && clients == 0 && takeoversInWindow < MAX_PER_WINDOW &&
        (!carPlayAppInstalled || userJustAsked)
}

/**
 * What to do when the unit answers a 5 GHz (or forced-band) group request with a failure.
 *
 * BUSY means the radio is mid-change and asking again helps. Any other answer is the unit refusing
 * the request itself: on a Seal 6 whose own Wi-Fi was joined to a 2.4 GHz network, all five 5 GHz
 * requests were refused within 4 to 216 ms each, and the four 2 s waits between them added 8.3 s
 * to every connection before the fallback that worked. One more try covers a radio that had only
 * just come up; after that the request is dropped until the unit's own Wi-Fi changes channel.
 */
internal object NativeBandFailurePolicy {
    const val REASON_BUSY = 2
    const val BUSY_RETRY_DELAY_MS = 2_000L
    const val REFUSED_RETRY_DELAY_MS = 1_000L
    const val MAX_REFUSED_RETRIES = 1

    /** The wait before asking for the band again, or null to stop asking and fall back. */
    fun retryDelayMs(reason: Int, retriesSoFar: Int, maxBusyRetries: Int): Long? = when {
        reason == REASON_BUSY -> if (retriesSoFar < maxBusyRetries) BUSY_RETRY_DELAY_MS else null
        else -> if (retriesSoFar < MAX_REFUSED_RETRIES) REFUSED_RETRY_DELAY_MS else null
    }

    /** A refusal is remembered for the station channel it happened on; BUSY is never remembered. */
    fun remembers(reason: Int): Boolean = reason != REASON_BUSY

    /** Whether a remembered refusal still stands: only while the unit's own Wi-Fi has not moved. */
    fun stillRefused(refusedAtStationMhz: Int?, stationMhzNow: Int): Boolean =
        refusedAtStationMhz != null && refusedAtStationMhz == stationMhzNow

    /**
     * Whether a group that is already up is worth making again to ask for the band afresh: the
     * request was refused with the unit's own Wi-Fi on [refusedAtStationMhz], and that Wi-Fi has
     * since left 2.4 GHz (it is off every network, or on a 5 GHz one). A group that is up is
     * otherwise kept for as long as the route runs, so a driver who took the car off its 2.4 GHz
     * network would stay on that channel until the app was restarted.
     *
     * Moving from one 2.4 GHz channel to another is not a reason: the radio is held on 2.4 GHz
     * just the same (the first car's own Wi-Fi went from 2412 to 2417 MHz between two
     * connections), and a working group would be dropped for a request that is refused again.
     * After the new request the refusal, if there is one, is remembered for the new channel, so
     * this cannot repeat without the Wi-Fi changing again.
     */
    fun worthAskingAgain(refusedAtStationMhz: Int?, stationMhzNow: Int): Boolean =
        refusedAtStationMhz != null && !stillRefused(refusedAtStationMhz, stationMhzNow) &&
            !com.andrerinas.openheadunit.utils.CarWifiStation.is24Ghz(stationMhzNow)
}
