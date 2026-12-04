package com.andrerinas.openheadunit.vehicle

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.AapTransport
import com.andrerinas.openheadunit.aap.protocol.messages.CarSpeedEvent
import com.andrerinas.openheadunit.aap.protocol.messages.DrivingStatusSensorEvent
import com.andrerinas.openheadunit.aap.protocol.messages.GearEvent
import com.andrerinas.openheadunit.aap.protocol.messages.ParkingBrakeEvent
import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.CarNightSignal
import com.andrerinas.openheadunit.utils.Settings
import java.lang.ref.WeakReference
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The car's own data (speed, gear, charge) for Android Auto, from whichever source this unit lets
 * an ordinary app read. See TsCarAdapterSource and BydSdkVehicleSource for what each needs.
 *
 * Lifecycle, with no hook in AapService:
 * - [prepare] (from NightModeManager.start, at connection start) checks the sources in the
 *   background, so service discovery does not wait for them.
 * - [sensorsToAnnounce] (service discovery) adds speed, gear and parking brake only for a source
 *   that answered with a real value in this process, and only with the setting on.
 * - [onSensorStarted] (the phone starting a sensor) begins reading twice a second and sending
 *   changes; reading stops by itself when that session's transport is gone.
 *
 * Fail-safe: no source, a refused permission, a missing class or the setting off all leave Android
 * Auto exactly as before (one "unrestricted" when the sensor channel opens, nothing else).
 */
internal object VehicleDataHub {

    private const val POLL_MS = 500L
    private const val BATTERY_EVERY_MS = 30_000L
    private const val ATTACH_WAIT_MS = 2_500L
    private const val ATTACH_STEP_MS = 150L
    private const val ANSWER_WAIT_MS = 1_000L
    private const val DISCOVERY_WAIT_MS = 1_200L
    private const val REPORT_WAIT_MS = 4_000L
    private const val SPEED_RESEND_MS = 1_000L
    private const val SPEED_STEP_E3 = 139 // 0.5 km/h in mm/s
    private const val SILENT_TICKS_BEFORE_NOTE = 20
    private const val REOPEN_EVERY_SILENT_TICKS = 10
    private const val HEADLIGHTS_MAX_AGE_MS = 10_000L
    private const val REPROBE_AFTER_MS = 60_000L

    private val VEHICLE_SENSORS = setOf(
        Sensors.SensorType.CAR_SPEED_VALUE,
        Sensors.SensorType.GEAR_VALUE,
        Sensors.SensorType.PARKING_BRAKE_VALUE,
        Sensors.SensorType.DRIVING_STATUS_VALUE,
    )

    private val handler: Handler by lazy {
        Handler(HandlerThread("BLYD-vehicle-data").apply { start() }.looper)
    }

    // Vehicle thread only.
    private var sources: List<VehicleDataSource>? = null
    private var session: Session? = null
    private var lastProbeLog: String? = null

    @Volatile private var appContext: Context? = null
    @Volatile private var probing: CountDownLatch? = null
    @Volatile private var lastProbeEndMs = 0L
    @Volatile private var lastAnnounced: List<String> = emptyList()

    /** The source verified in this process, if any. */
    @Volatile var active: VehicleDataSource? = null
        private set

    /** The last plausible reading from [active]. */
    @Volatile var latest: VehicleReading? = null
        private set

    private class Session(val transport: WeakReference<AapTransport>) {
        val started = HashSet<Int>()
        var speedE3: Int? = null
        var speedAt = 0L
        var gear: VehicleGear? = null
        var brake: Boolean? = null
        var restricted: Boolean? = null
        var lastBatteryAt = 0L
        var lastBatteryLogged: Int? = null
        var silentTicks = 0
        var running = false

        fun forget(type: Int) {
            when (type) {
                Sensors.SensorType.CAR_SPEED_VALUE -> speedE3 = null
                Sensors.SensorType.GEAR_VALUE -> gear = null
                Sensors.SensorType.PARKING_BRAKE_VALUE -> brake = null
                Sensors.SensorType.DRIVING_STATUS_VALUE -> restricted = null
            }
        }
    }

    /**
     * Checks the sources in the background, only when the user switched the feature on: a
     * connection must not ask the car's service anything otherwise. Cheap when a source is already
     * in use or a check is running. Safe from any thread.
     */
    fun prepare(context: Context) {
        val app = context.applicationContext ?: context
        appContext = app
        val choice = runCatching { App.provide(app).settings.vehicleDataSensorsChoice }.getOrNull()
        if (choice != true) return
        startProbe(app)
    }

    /**
     * The settings screen's check, so it can say what this car offers before the switch is turned
     * on. Runs in the background while no session depends on the car's service, then calls [onDone]
     * on the main thread. Does nothing when a source is already known.
     */
    fun checkForSettings(context: Context, onDone: () -> Unit) {
        val app = context.applicationContext ?: context
        appContext = app
        startProbe(app, minIntervalMs = 0L)
        val latch = probing ?: return
        Thread({
            runCatching { latch.await(REPORT_WAIT_MS, TimeUnit.MILLISECONDS) }
            Handler(Looper.getMainLooper()).post(onDone)
        }, "BLYD-vehicle-check").start()
    }

    /**
     * Starts a check unless a source is in use, one is running, or one ended less than a minute ago
     * (the connection's own check, which discovery must not repeat and wait for).
     */
    private fun startProbe(app: Context, minIntervalMs: Long = REPROBE_AFTER_MS) {
        val latch = synchronized(this) {
            if (active != null || probing?.count == 1L) return
            if (lastProbeEndMs != 0L && SystemClock.elapsedRealtime() - lastProbeEndMs < minIntervalMs) return
            CountDownLatch(1).also { probing = it }
        }
        handler.post { probe(app, latch) }
    }

    private fun probe(app: Context, latch: CountDownLatch) {
        val list = sources ?: listOf<VehicleDataSource>(TsCarAdapterSource(handler), BydSdkVehicleSource())
            .also { sources = it }
        for (source in list) {
            try {
                source.open(app)
            } catch (t: Throwable) {
                AppLog.w("Vehicle data: ${source.label} could not start: ${VehicleText.of(t)}")
            }
        }
        val started = SystemClock.elapsedRealtime()
        fun attempt() {
            var found: Pair<VehicleDataSource, VehicleReading>? = null
            var answered = false
            for (source in list) {
                val reading = runCatching { source.read(withBattery = true) }.getOrNull() ?: continue
                answered = true
                if (reading.verifies) {
                    found = source to reading
                    break
                }
            }
            val waited = SystemClock.elapsedRealtime() - started
            // Wait for a source still connecting, and briefly for a first real value from one that
            // answers (a service can be up before the car's data has reached it).
            val worthWaiting = list.any { it.pending } || (answered && waited < ANSWER_WAIT_MS)
            if (found == null && waited < ATTACH_WAIT_MS && worthWaiting) {
                handler.postDelayed({ attempt() }, ATTACH_STEP_MS)
                return
            }
            finishProbe(app, found, waited, latch)
        }
        attempt()
    }

    private fun finishProbe(app: Context, found: Pair<VehicleDataSource, VehicleReading>?, waitedMs: Long, latch: CountDownLatch) {
        active = found?.first
        latest = found?.second
        val summary = if (found == null) VehicleProbeSummary.NOTHING_FOUND
            else VehicleProbeSummary.of(found.first.key, found.second)
        runCatching {
            val settings = App.provide(app).settings
            settings.vehicleDataLastProbe = VehicleProbeSummary.merge(settings.vehicleDataLastProbe, summary)
        }
        val line = if (found != null) {
            "Vehicle data: using ${found.first.label}: ${found.second.describe()}"
        } else {
            "Vehicle data: no source this unit lets BLYD read (the diagnostic report's Vehicle data section says why)"
        }
        if (line != lastProbeLog) AppLog.i("$line [checked in $waitedMs ms]")
        lastProbeLog = line
        lastProbeEndMs = SystemClock.elapsedRealtime()
        latch.countDown()
    }

    /**
     * The car sensors to add to service discovery. Waits briefly for a check still running (never
     * on the main thread), and adds nothing unless a source answered with a real value and the
     * setting is on.
     */
    fun sensorsToAnnounce(context: Context, settings: Settings): List<Sensors.SensorType> {
        prepare(context)
        val latch = probing
        val looper = Looper.myLooper()
        if (latch != null && looper != Looper.getMainLooper() && looper != handler.looper) {
            runCatching { latch.await(DISCOVERY_WAIT_MS, TimeUnit.MILLISECONDS) }
        }
        val reading = latest
        val out = mutableListOf<Sensors.SensorType>()
        // Read after the wait: a first check in this session sets the setting's default.
        if (active != null && reading != null && settings.vehicleDataSensors) {
            if (reading.speedKmh != null) out += Sensors.SensorType.CAR_SPEED
            if (reading.gear != null) {
                out += Sensors.SensorType.GEAR
                out += Sensors.SensorType.PARKING_BRAKE
            }
        }
        lastAnnounced = out.map { it.name }
        AppLog.i("[ServiceDiscovery] Car data sensors: " + when {
            out.isNotEmpty() -> out.joinToString { it.name } + " from ${active?.label}"
            settings.vehicleDataSensorsChoice == false -> "none (switched off in settings)"
            active == null -> "none (no readable source on this unit)"
            else -> "none (the last reading had no speed or gear)"
        })
        return out
    }

    /** Call when the phone starts a sensor. Starts reading the car for this session if it is one of ours. */
    fun onSensorStarted(context: Context, transport: AapTransport, type: Int) {
        if (type !in VEHICLE_SENSORS || active == null) return
        if (!runCatching { App.provide(context).settings.vehicleDataSensors }.getOrDefault(false)) return
        handler.post {
            val current = session
            val s = if (current != null && current.transport.get() === transport) current else {
                Session(WeakReference(transport)).also {
                    session = it
                    AppLog.i("Vehicle data: sending ${active?.label} readings to Android Auto")
                }
            }
            s.started += type
            s.forget(type)
            (readNow(withBattery = false) ?: latest)?.let { publish(s, transport, it) }
            if (!s.running) {
                s.running = true
                handler.postDelayed({ tick(s) }, POLL_MS)
            }
        }
    }

    private fun tick(s: Session) {
        if (session !== s) return
        val transport = s.transport.get()
        if (transport == null || !transport.isAlive) {
            s.running = false
            session = null
            AppLog.i("Vehicle data: the Android Auto session ended; stopped reading the car")
            return
        }
        val now = SystemClock.elapsedRealtime()
        val withBattery = now - s.lastBatteryAt >= BATTERY_EVERY_MS
        val reading = readNow(withBattery)
        if (reading == null) {
            s.silentTicks++
            if (s.silentTicks == SILENT_TICKS_BEFORE_NOTE) {
                AppLog.w("Vehicle data: ${active?.label} has not answered for ${SILENT_TICKS_BEFORE_NOTE * POLL_MS / 1000} s; " +
                    "Android Auto keeps the last state")
            }
            // A source whose binding died is bound again here; open() returns at once when bound.
            if (s.silentTicks % REOPEN_EVERY_SILENT_TICKS == 0) appContext?.let { ctx -> runCatching { active?.open(ctx) } }
        } else {
            if (s.silentTicks >= SILENT_TICKS_BEFORE_NOTE) AppLog.i("Vehicle data: ${active?.label} answers again")
            s.silentTicks = 0
            if (withBattery) {
                s.lastBatteryAt = now
                noteBattery(s, reading)
            }
            publish(s, transport, reading)
        }
        handler.postDelayed({ tick(s) }, POLL_MS)
    }

    private fun readNow(withBattery: Boolean): VehicleReading? {
        val source = active ?: return null
        val reading = runCatching { source.read(withBattery) }.getOrNull() ?: return null
        val previous = latest
        // Charge and range are read every 30 s; in between, the last values stand.
        val merged = if (withBattery || previous == null) reading
            else reading.copy(batteryPercent = previous.batteryPercent, rangeKm = previous.rangeKm)
        latest = merged
        return merged
    }

    private fun publish(s: Session, transport: AapTransport, r: VehicleReading) {
        val now = SystemClock.elapsedRealtime()
        val speed = r.speedKmh
        if (speed != null && Sensors.SensorType.CAR_SPEED_VALUE in s.started) {
            val e3 = DrivingStatePolicy.speedE3(speed)
            val last = s.speedE3
            if (last == null || abs(e3 - last) >= SPEED_STEP_E3 || now - s.speedAt >= SPEED_RESEND_MS) {
                if (transport.send(CarSpeedEvent(e3))) {
                    s.speedE3 = e3
                    s.speedAt = now
                }
            }
        }
        val gear = r.gear
        if (gear != null) {
            if (Sensors.SensorType.GEAR_VALUE in s.started && gear != s.gear &&
                transport.send(GearEvent(DrivingStatePolicy.aaGear(gear)))) {
                s.gear = gear
            }
            val brake = DrivingStatePolicy.parkingBrake(gear)
            if (Sensors.SensorType.PARKING_BRAKE_VALUE in s.started && brake != s.brake &&
                transport.send(ParkingBrakeEvent(brake))) {
                s.brake = brake
            }
        }
        if (Sensors.SensorType.DRIVING_STATUS_VALUE in s.started) {
            val restricted = DrivingStatePolicy.restricted(r.gear, r.speedKmh, s.restricted)
            if (restricted != null && restricted != s.restricted &&
                transport.send(DrivingStatusSensorEvent(DrivingStatePolicy.drivingStatus(restricted)))) {
                AppLog.i("Vehicle data: Android Auto told the car is " +
                    (if (restricted) "driving (restricted)" else "parked (unrestricted)") + ": ${r.describe()}")
                s.restricted = restricted
            }
        }
    }

    private fun noteBattery(s: Session, r: VehicleReading) {
        val percent = r.batteryPercent?.roundToInt() ?: return
        if (percent == s.lastBatteryLogged) return
        s.lastBatteryLogged = percent
        AppLog.i("Vehicle data: battery $percent%, range ${r.rangeKm?.let { "$it km" } ?: "unknown"} " +
            "(not sent to Android Auto: its protocol here has no electric-vehicle fields)")
    }

    /** Headlights from a fresh reading, for the night-mode car signal; null when no source reports them. */
    fun headlights(maxAgeMs: Long = HEADLIGHTS_MAX_AGE_MS): Boolean? {
        val r = latest ?: return null
        if (SystemClock.elapsedRealtime() - r.atMs > maxAgeMs) return null
        return r.headlightsOn
    }

    /**
     * The diagnostic report's "Vehicle data" section. Runs a check if none has run, so a report from
     * a car that never connected a phone still answers. Call off the main thread; on it, the section
     * says only what is already known.
     */
    fun report(context: Context): List<String> {
        val app = context.applicationContext ?: context
        appContext = app
        val out = mutableListOf("--- Vehicle data (read-only) ---")
        val settings = runCatching { App.provide(app).settings }.getOrNull()
        if (settings != null) {
            val choice = settings.vehicleDataSensorsChoice
            out += "Car data for Android Auto: switch=" + (choice?.let { if (it) "on" else "off" } ?: "not set (off)") +
                ", in effect=${if (settings.vehicleDataSensors) "on" else "off"}, stored check result=" +
                settings.vehicleDataLastProbe.ifEmpty { "never checked" }
        }
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        if (!onMain) {
            startProbe(app, minIntervalMs = 0L)
            runCatching { probing?.await(REPORT_WAIT_MS, TimeUnit.MILLISECONDS) }
        }
        out += if (onMain) listOf("(sources not described: the report was built on the main thread)")
            else onVehicleThread { sources.orEmpty().flatMap { it.describe() } } ?: listOf("(sources busy; not described)")
        out += "In use: ${active?.label ?: "none"}; latest reading: ${latest?.describe() ?: "none"}"
        out += "Car sensors announced to Android Auto at the last connection: " +
            lastAnnounced.ifEmpty { listOf("none") }.joinToString()
        out += "Battery and range: logged only. This protocol version has no electric-vehicle fields, and " +
            "sending charge as fuel level would give a plug-in hybrid's maps the wrong tank."
        val carModeKey = runCatching {
            android.provider.Settings.System.getString(app.contentResolver, "car_mode") != null
        }.getOrDefault(false)
        val lightSensor = runCatching {
            (app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_LIGHT) != null
        }.getOrDefault(false)
        out += "Night mode: strategy=${settings?.nightMode}; car_mode key=${if (carModeKey) "present" else "absent"}; " +
            "${CarNightSignal.describe(app)}; ambient light sensor=${if (lightSensor) "present" else "absent"}; " +
            "headlights=${headlights()?.let { if (it) "on" else "off" } ?: "not reported"}"
        out += "Android Automotive build=" + runCatching {
            app.packageManager.hasSystemFeature("android.hardware.type.automotive")
        }.getOrDefault(false)
        out += "Steering-wheel keys: each key BLYD cannot send is logged as \"KeyCode: unhandled key\" with its scan code and source."
        return out.map { VehicleText.mask(it) }
    }

    private fun <T> onVehicleThread(block: () -> T): T? {
        if (Looper.myLooper() == handler.looper) return block()
        val task = FutureTask(Callable { block() })
        handler.post(task)
        return runCatching { task.get(REPORT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
    }
}
