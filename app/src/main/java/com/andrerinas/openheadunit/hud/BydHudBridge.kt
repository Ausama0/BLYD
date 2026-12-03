package com.andrerinas.openheadunit.hud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import com.andrerinas.openheadunit.utils.AppLog
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Publishes CarPlay route arrows, distance and street to BYD's native windshield HUD. */
internal object BydHudBridge {
    private const val TAG = "DiAuto-BYD-HUD"
    internal const val SOMEIP_PACKAGE = "com.ts.car.someip.service"
    internal const val SOMEIP_CLASS = "com.ts.car.someip.service.manager.SomeIpServerService"
    private const val SOMEIP_ACTION = "com.ts.car.someip.SomeIpServerService"
    private const val SOMEIP_TOKEN = "ts.car.someip.sdk.ISomeIpServerInterface"
    private const val CALLBACK_TOKEN = "ts.car.someip.sdk.ISomeIpCallback"
    private const val SERVICE_ID = BydHudProtocol.SERVICE_TOPIC
    private const val HUD_TOPIC = BydHudProtocol.NAVIGATION_TOPIC
    private const val TX_REGISTER_CALLBACK = 1
    private const val TX_START_SERVICE = 4
    private const val TX_FIRE_EVENT = 6
    private const val ICON_ASSET_DIR = "byd-hud-icons"

    private val callbacks = Executors.newSingleThreadExecutor { task ->
        Thread(task, "diauto-hud-callback").apply { isDaemon = true }
    }
    private val lock = Any()
    private var guidance: BydGuidance? = null
    private var context: Context? = null
    private var binder: IBinder? = null
    private var binding = false
    private var started = false
    private var senderStarted = false
    private var guidanceSentLogged = false
    private var showing = false
    private var lastSendResult: Int? = null
    private var sendCount = 0L
    private var icons: Map<Int, ByteArray>? = null
    private var refusedBinds = 0
    private var nextBindAtMillis = 0L

    /**
     * What the diagnostic report needs from this path, which used to reach only logcat: one line per
     * change of each outcome (bind, start, HUD acceptance), never one per 300 ms send.
     */
    private val notes = HashMap<String, String>()

    private fun note(key: String, message: String) {
        synchronized(notes) {
            if (notes[key] == message) return
            notes[key] = message
        }
        AppLog.i("BYD navigation (SOME/IP HUD): $message")
    }

    // The gateway pings registered callbacks and drops registrations that do not answer like an AIDL stub.
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
            INTERFACE_TRANSACTION -> { reply?.writeString(CALLBACK_TOKEN); true }
            FIRST_CALL_TRANSACTION -> {
                data.enforceInterface(CALLBACK_TOKEN)
                reply?.writeNoException()
                reply?.writeInt(0)
                true
            }
            FIRST_CALL_TRANSACTION + 1 -> {
                data.enforceInterface(CALLBACK_TOKEN)
                val ready = data.readInt() != 0
                Log.i(TAG, "SOME/IP HAL ready=$ready")
                note("hal", "the gateway reports its vehicle link ready=$ready")
                reply?.writeNoException()
                true
            }
            FIRST_CALL_TRANSACTION + 2 -> {
                data.enforceInterface(CALLBACK_TOKEN)
                reply?.writeNoException()
                reply?.writeInt(0) // No response to an unsupported request.
                reply?.writeInt(0) // No modified input parcel.
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    fun initialize(appContext: Context) = synchronized(lock) {
        if (context == null) context = appContext.applicationContext
        bindLocked()
        if (!senderStarted) {
            senderStarted = true
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "diauto-byd-hud").apply { isDaemon = true }
            }.scheduleWithFixedDelay(::tick, BydHudProtocol.REPEAT_MILLIS, BydHudProtocol.REPEAT_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    fun update(value: BydGuidance?) = synchronized(lock) {
        guidance = value
        sendCurrentLocked()
    }

    private fun tick() = synchronized(lock) {
        if (binder == null && !binding && SystemClock.elapsedRealtime() >= nextBindAtMillis) bindLocked()
        sendCurrentLocked()
    }

    private fun enabled(): Boolean = context?.let { com.andrerinas.openheadunit.utils.Settings(it).bydNavigationEnabled } ?: false

    private fun sendCurrentLocked() {
        if (binder == null || !started) return
        if (!enabled()) {
            clearHudLocked()
            return
        }
        val guidance = guidance?.takeIf { System.nanoTime() - it.updatedNs < 30_000_000_000L }
        if (guidance == null) {
            clearHudLocked()
            return
        }
        val payload = BydHudPayload.guidance(
            distanceMeters = guidance.distanceMeters,
            maneuver = guidance.hudArrow,
            icon = iconFor(guidance.gaodeIcon),
            road = guidance.road,
        )
        val accepted = sendLocked(payload)
        if (accepted && !guidanceSentLogged) {
            guidanceSentLogged = true
            Log.i(TAG, "HUD experiment B (300ms repeat, fixed field2=2): gateway accepted guidance; rendering unconfirmed")
            note("guidance", "the gateway accepted guidance (arrow, distance, street). " +
                "Android does not report whether the HUD draws it; check the windshield.")
        }
        if (accepted) showing = true
    }

    private fun clearHudLocked() {
        if (!showing) return
        if (!sendLocked(BydHudPayload.clear())) return
        showing = false
        guidanceSentLogged = false
        note("guidance", "guidance cleared")
    }

    // Arrow-less maneuvers (roundabouts, destination) are only visible through the field-8 icon.
    private fun iconFor(gaode: Int): ByteArray? {
        if (gaode <= 0) return null
        val loaded = icons ?: loadIcons().also { icons = it }
        return loaded[gaode]
    }

    private fun loadIcons(): Map<Int, ByteArray> {
        val assets = context?.assets ?: return emptyMap()
        return runCatching {
            assets.list(ICON_ASSET_DIR).orEmpty().mapNotNull { name ->
                val code = name.removePrefix("0x").removeSuffix(".png").toIntOrNull(16) ?: return@mapNotNull null
                code to assets.open("$ICON_ASSET_DIR/$name").use { it.readBytes() }
            }.toMap()
        }.onFailure { Log.w(TAG, "HUD icons unavailable", it) }.getOrDefault(emptyMap())
    }

    private fun bindLocked() {
        val appContext = context ?: return
        if (binder != null || binding) return
        try {
            // The gateway's onUnbind requires a MIME type; a typeless bind crashes the whole SOME/IP process.
            val intent = Intent(SOMEIP_ACTION).apply {
                setClassName(SOMEIP_PACKAGE, SOMEIP_CLASS)
                type = appContext.packageName
            }
            binding = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (binding) {
                Log.i(TAG, "bindService=true")
                refusedBinds = 0
                note("bind", "bind to $SOMEIP_PACKAGE requested")
            } else {
                refused(null)
            }
        } catch (error: Throwable) {
            binding = false
            if (refusedBinds == 0) Log.w(TAG, "cannot bind SOME/IP service", error)
            refused(error)
        }
    }

    // A refused bind backs off (300 ms doubling to a minute) instead of retrying on every 300 ms tick.
    private fun refused(error: Throwable?) {
        refusedBinds++
        nextBindAtMillis = SystemClock.elapsedRealtime() + BydHudProtocol.bindRetryMillis(refusedBinds)
        if (refusedBinds == 1) Log.i(TAG, "bindService=false; retrying with backoff up to ${BydHudProtocol.MAX_BIND_RETRY_MILLIS / 1000}s")
        note("bind", if (error != null) "cannot bind $SOMEIP_PACKAGE (${error.javaClass.simpleName}: ${error.message}); retrying up to once a minute"
            else "Android refused to bind $SOMEIP_PACKAGE (bindService=false); retrying up to once a minute")
    }

    private fun onGatewayCallback(action: () -> Unit) {
        callbacks.execute {
            synchronized(lock) {
                runCatching(action).onFailure { Log.w(TAG, "gateway callback failed", it) }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) = onGatewayCallback {
            binder = service
            binding = true
            val registered = transactLocked(TX_REGISTER_CALLBACK, returnsValue = false) { it.writeStrongBinder(callback) }
            val startResult = if (registered == 0) transactLocked(TX_START_SERVICE) { it.writeLong(SERVICE_ID) } else -1
            // Firmware explicitly treats 13 as an already-started service.
            started = BydHudProtocol.serviceStarted(startResult)
            Log.i(TAG, "SOME/IP connected, callback=$registered startResult=$startResult started=$started")
            note("connect", "connected; callback registration=$registered, start of the HUD service=$startResult " +
                if (started) "(started)" else "(refused, so nothing is sent; 0 or 13 mean started)")
            showing = false
            sendCurrentLocked()
        }

        // BIND_AUTO_CREATE reconnects after a gateway restart without a second binding.
        override fun onServiceDisconnected(name: ComponentName) = onGatewayCallback {
            binder = null
            started = false
            note("connect", "the gateway disconnected; Android reconnects it when it restarts")
        }

        override fun onBindingDied(name: ComponentName) = onGatewayCallback {
            note("connect", "the binding died; binding again")
            resetBindingLocked()
        }
        override fun onNullBinding(name: ComponentName) = onGatewayCallback {
            note("connect", "the gateway returned no interface to BLYD (null binding)")
            resetBindingLocked()
        }
    }

    private inline fun transactLocked(code: Int, returnsValue: Boolean = true, write: (Parcel) -> Unit): Int {
        val target = binder ?: return -1
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SOMEIP_TOKEN)
            write(data)
            check(target.transact(code, data, reply, 0)) { "Unsupported transaction $code" }
            reply.readException()
            if (returnsValue) reply.readInt() else 0
        } catch (error: Throwable) {
            Log.w(TAG, "SOME/IP transaction $code failed", error)
            -1
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun sendLocked(payload: ByteArray): Boolean {
        if (binder == null) return false
        val result = transactLocked(TX_FIRE_EVENT) {
            it.writeInt(1)
            it.writeLong(HUD_TOPIC)
            it.writeLong(System.currentTimeMillis())
            it.writeInt(payload.size)
            it.writeByteArray(payload)
        }
        sendCount++
        if (lastSendResult != result || sendCount <= 5 || sendCount % 100L == 0L) {
            Log.i(TAG, "HUD fireEvent count=$sendCount result=$result bytes=${payload.size}")
            lastSendResult = result
        }
        note("send", if (result == 0) "the gateway accepts HUD messages (result 0)"
            else "the gateway refused a HUD message (result $result); retrying every ${BydHudProtocol.REPEAT_MILLIS} ms")
        if (result != 0) {
            if (binder?.isBinderAlive != true) resetBindingLocked()
        }
        return BydHudProtocol.eventAccepted(result)
    }

    private fun resetBindingLocked() {
        val appContext = context
        if (appContext != null && binding) {
            runCatching { appContext.unbindService(connection) }
        }
        binder = null
        binding = false
        started = false
        showing = false
        guidanceSentLogged = false
    }
}
