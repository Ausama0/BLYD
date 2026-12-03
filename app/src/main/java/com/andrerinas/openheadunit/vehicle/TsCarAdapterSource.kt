package com.andrerinas.openheadunit.vehicle

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File
import java.util.concurrent.Executor

/**
 * The car's data through BYD's TS car adapter, the broker service the car's own settings and
 * climate apps use on DiLink 5 (`com.ts.appservice.caradapter/.CarAdapterService`).
 *
 * Why this path: BYD's vehicle SDK (`android.hardware.bydauto`) answers an ordinary app with
 * "permission deny" - its read permissions are signature-level and only the ADB shell gets through
 * - and the TS client library that wraps this service is hidden-API blocked for apps. The service
 * itself is exported and checks no permission, so it is reached here with plain public Binder calls.
 * On a Sealion 7 (DiLink 5.0) other ordinary apps read speed, gear, charge and range this way
 * (github.com/jasoisjaso/byd-nag-killer, github.com/CRCinAU/abrp-telemetry-sl7). Whether the
 * Sealion 06's firmware has the service is what a report from the car shows.
 *
 * Safety: only methods whose names start with "get" are called, and only with command numbers read
 * by name from this car's own /system/framework/ts-framework.jar. Nothing is ever written, and no
 * number is guessed: a number from another firmware build could be a setter on this one.
 *
 * Needs `<queries><package android:name="com.ts.appservice.caradapter"/></queries>` in the manifest
 * (target SDK 30+ hides other packages, and the bind then fails as "not found").
 */
internal class TsCarAdapterSource(private val handler: Handler) : VehicleDataSource {

    companion object {
        const val PACKAGE = "com.ts.appservice.caradapter"
        private const val SERVICE = "com.ts.appservice.caradapter.CarAdapterService"
        const val FRAMEWORK_JAR = "/system/framework/ts-framework.jar"

        private const val ADAPTER = "com.ts.lib.caradapter.ICarAdapterService"
        private const val LOOKUP = "TRANSACTION_getCarAdapterService"
        private const val STUB_PREFIX = "Lcom/ts/lib/caradapter/"

        /** The adapter's sub-services this source reads, by the name the adapter looks them up with. */
        private val INTERFACES = linkedMapOf(
            "sensor" to "com.ts.lib.caradapter.sensor.ICarSensorService",
            "cabin" to "com.ts.lib.caradapter.cabin.ICabinService",
            "setting" to "com.ts.lib.caradapter.setting.ISettingService",
            "general" to "com.ts.lib.caradapter.general.ICarGeneralService",
        )

        /** Getter names worth naming in a report as possible light or day/night sources. */
        private val LIGHT_HINT = Regex("(?i)light|lamp|beam|night|illum|dark|daytime|dayn")

        fun stubOf(descriptor: String): String = "L" + descriptor.replace('.', '/') + "\$Stub;"
    }

    override val key = "ts"
    override val label = "TS car adapter"

    /** Bound, and the service has not connected yet. */
    override val pending: Boolean get() = bound && !connected

    private var appContext: Context? = null
    private var bound = false
    private var connected = false
    private val logged = HashSet<String>()

    @Volatile private var status = "not checked"
    @Volatile private var codes: Map<String, Map<String, Int>>? = null
    @Volatile private var codesError: String? = null
    @Volatile private var packageVisible: Boolean? = null
    @Volatile private var attached: Map<String, IBinder> = emptyMap()
    @Volatile private var lastReading: VehicleReading? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            // Sub-service lookups are binder calls: never on the main thread.
            handler.post { attach(service) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            handler.post {
                attached = emptyMap()
                connected = false
                setStatus("service stopped; Android restarts it and BLYD attaches again")
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            handler.post {
                unbind()
                setStatus("binding died; bound again at the next check")
            }
        }

        override fun onNullBinding(name: ComponentName?) {
            handler.post {
                connected = true
                setStatus("the service gave no interface")
            }
        }
    }

    override fun open(context: Context) {
        val app = context.applicationContext ?: context
        appContext = app
        if (bound) return
        val jar = File(FRAMEWORK_JAR)
        if (!jar.isFile) {
            setStatus("no $FRAMEWORK_JAR on this unit")
            return
        }
        packageVisible = runCatching { app.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)
        if (codes == null && codesError == null) {
            val started = SystemClock.elapsedRealtime()
            try {
                codes = DexConstants.readJar(jar) { it.startsWith(STUB_PREFIX) && it.endsWith("\$Stub;") }
                AppLog.i("Vehicle data: read ${codes?.size ?: 0} car adapter interfaces from the framework in " +
                    "${SystemClock.elapsedRealtime() - started} ms")
            } catch (t: Throwable) {
                codesError = VehicleText.of(t)
            }
        }
        if (codes?.get(stubOf(ADAPTER))?.get(LOOKUP) == null) {
            setStatus("command numbers not found in $FRAMEWORK_JAR (${codesError ?: "no adapter lookup"})")
            return
        }
        val intent = Intent(ADAPTER).setClassName(PACKAGE, SERVICE)
        bound = try {
            if (Build.VERSION.SDK_INT >= 29) {
                app.bindService(intent, Context.BIND_AUTO_CREATE, Executor { handler.post(it) }, connection)
            } else {
                app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }
        } catch (t: Throwable) {
            setStatus("bind refused: ${VehicleText.of(t)}")
            false
        }
        if (bound) {
            setStatus("binding")
        } else {
            runCatching { app.unbindService(connection) }
            if (!status.startsWith("bind refused")) {
                setStatus("service not found" + if (packageVisible == false)
                    " (package not installed, or not visible: the manifest needs its <queries> entry)" else "")
            }
        }
    }

    private fun unbind() {
        attached = emptyMap()
        connected = false
        if (bound) runCatching { appContext?.unbindService(connection) }
        bound = false
    }

    private fun attach(adapter: IBinder?) {
        connected = true
        if (adapter == null) {
            setStatus("the service gave no interface")
            return
        }
        val descriptor = runCatching { adapter.interfaceDescriptor }.getOrNull()
        if (descriptor != ADAPTER) {
            setStatus("unexpected interface ${VehicleText.clean(descriptor)}; not used")
            return
        }
        val lookup = codes?.get(stubOf(ADAPTER))?.get(LOOKUP) ?: return
        val found = LinkedHashMap<String, IBinder>()
        for ((name, expected) in INTERFACES) {
            val sub = lookupInterface(adapter, lookup, name) ?: continue
            val actual = runCatching { sub.interfaceDescriptor }.getOrNull()
            if (actual == expected) {
                found[name] = sub
            } else {
                logOnce("iface-$name", "Vehicle data: car adapter '$name' is ${VehicleText.clean(actual)}, not $expected; not used")
            }
        }
        attached = found
        setStatus(if (found.isEmpty()) "connected, but none of its interfaces answered" else "connected: ${found.keys.joinToString()}")
    }

    private fun lookupInterface(adapter: IBinder, code: Int, name: String): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ADAPTER)
            data.writeString(name)
            if (!adapter.transact(code, data, reply, 0)) return null
            reply.readException()
            return reply.readStrongBinder()
        } catch (t: Throwable) {
            logOnce("lookup-$name", "Vehicle data: car adapter lookup of '$name' failed: ${VehicleText.of(t)}")
            return null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    override fun read(withBattery: Boolean): VehicleReading? {
        if (attached.isEmpty()) return null
        val speed = callFloat("sensor", "getCurrentSpeed")?.let { VehicleValues.speedKmh(it) }
        val gear = callInt("cabin", "getGear")?.let { VehicleGear.fromByd(it) }
        var battery: Float? = null
        var range: Int? = null
        if (withBattery) {
            battery = callInt("setting", "getSocValue")?.let { VehicleValues.batteryPercent(it) }
                ?: callFloat("general", "getElecPercentageValue")?.let { VehicleValues.batteryPercent(it.toDouble()) }
            range = callInt("general", "getElecDrivingRangeValue")?.let { VehicleValues.rangeKm(it) }
        }
        if (speed == null && gear == null && battery == null && range == null) return null
        return VehicleReading(speed, gear, battery, range, null, SystemClock.elapsedRealtime()).also { lastReading = it }
    }

    private fun callInt(iface: String, method: String): Int? = call(iface, method) { it.readInt() }

    private fun callFloat(iface: String, method: String): Float? = call(iface, method) { it.readFloat() }

    private fun <T> call(iface: String, method: String, result: (Parcel) -> T): T? {
        // Getters only, with numbers read from this car's own framework file. See the class comment.
        if (!method.startsWith("get")) return null
        val binder = attached[iface] ?: return null
        val descriptor = INTERFACES[iface] ?: return null
        val code = codes?.get(stubOf(descriptor))?.get("TRANSACTION_$method") ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            if (!binder.transact(code, data, reply, 0)) return null
            reply.readException()
            return result(reply)
        } catch (t: Throwable) {
            logOnce("call-$method", "Vehicle data: car adapter $method failed: ${VehicleText.of(t)}")
            return null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    override fun describe(): List<String> {
        val out = mutableListOf("$label ($PACKAGE, no permission needed): $status")
        out += "  framework file $FRAMEWORK_JAR: " + if (File(FRAMEWORK_JAR).isFile) "present" else "absent"
        out += "  package visible to BLYD: " + when (packageVisible) {
            true -> "yes"
            false -> "no (not installed, or the manifest lacks its <queries> entry)"
            null -> "not checked"
        }
        codesError?.let { out += "  command numbers unreadable: $it" }
        codes?.let { c ->
            out += "  interfaces in the framework: ${c.size}; used: " + INTERFACES.entries.joinToString { (name, d) ->
                "$name=" + (c[stubOf(d)]?.let { "${it.size} commands" } ?: "absent")
            }
            val wanted = listOf("sensor" to "getCurrentSpeed", "cabin" to "getGear", "setting" to "getSocValue",
                "general" to "getElecPercentageValue", "general" to "getElecDrivingRangeValue")
            out += "  getters on this firmware: " + wanted.joinToString { (iface, m) ->
                "$m=" + if (c[stubOf(INTERFACES.getValue(iface))]?.containsKey("TRANSACTION_$m") == true) "yes" else "no"
            }
            val lights = c.entries.flatMap { (stub, consts) ->
                val iface = stub.removePrefix(STUB_PREFIX).removeSuffix("\$Stub;").replace('/', '.')
                consts.keys.map { it.removePrefix("TRANSACTION_") }
                    .filter { it.startsWith("get") && LIGHT_HINT.containsMatchIn(it) }
                    .map { "$iface.$it" }
            }.sorted()
            out += "  getters that may carry light or day/night state (named only, not called): " +
                (if (lights.isEmpty()) "none" else VehicleText.clean(lights.take(30).joinToString()))
        }
        out += "  last reading: " + (lastReading?.describe() ?: "none")
        return out
    }

    private fun setStatus(text: String) {
        if (text != status) AppLog.i("Vehicle data: $label: $text")
        status = text
    }

    private fun logOnce(key: String, line: String) {
        if (logged.add(key)) AppLog.w(line)
    }
}
