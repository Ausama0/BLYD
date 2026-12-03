package com.andrerinas.openheadunit.vehicle

import android.content.Context
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import java.lang.reflect.Method

/**
 * The car's data through BYD's own vehicle SDK (`android.hardware.bydauto.*Device`), by reflection.
 *
 * Expected to be refused on DiLink 5.0 without ADB, and kept as a fallback only because one report
 * settles it for this firmware: every getter ends in BYD's `autoservice`, which lets callers below
 * uid 10000 (root, system, the ADB shell) through and asks an app for the device's
 * `BYDAUTO_<DEVICE>_GET` permission, which is signature-level - declaring it does nothing and
 * `pm grant` refuses it (github.com/3freet/BYD-Assistant-NG docs/byd-internals/hal-and-permissions.md;
 * DiPlay docs/BYD_NAVIGATION.md: "apps need a BYD signature for them"). On some DiLink 5 builds the
 * classes are not even on the boot class path. A refusal is recorded and the source stays unused.
 *
 * Read-only: only the getters below are called.
 */
internal class BydSdkVehicleSource : VehicleDataSource {

    override val key = "sdk"
    override val label = "BYD vehicle SDK"

    /** Lookups are synchronous: after open() there is nothing to wait for. */
    override val pending: Boolean get() = false

    private class Device(val className: String) {
        var instance: Any? = null
        var problem: String? = null
        val lastRaw = LinkedHashMap<String, String>()
    }

    private val speed = Device("android.hardware.bydauto.speed.BYDAutoSpeedDevice")
    private val gearbox = Device("android.hardware.bydauto.gearbox.BYDAutoGearboxDevice")
    private val statistic = Device("android.hardware.bydauto.statistic.BYDAutoStatisticDevice")
    private val light = Device("android.hardware.bydauto.light.BYDAutoLightDevice")
    private val devices = listOf(speed, gearbox, statistic, light)

    private var opened = false
    private val logged = HashSet<String>()
    @Volatile private var lastReading: VehicleReading? = null

    override fun open(context: Context) {
        if (opened) return
        opened = true
        for (device in devices) {
            try {
                val cls = Class.forName(device.className)
                // getInstance only returns the SDK's handle; nothing is sent to the car.
                device.instance = cls.getMethod("getInstance", Context::class.java).invoke(null, context.applicationContext)
                if (device.instance == null) device.problem = "getInstance returned nothing"
            } catch (t: Throwable) {
                device.problem = if (t is ClassNotFoundException) "class not on this unit" else VehicleText.of(t)
            }
        }
        val missing = devices.filter { it.instance == null }
        if (missing.isNotEmpty()) {
            AppLog.i("Vehicle data: $label: " + missing.joinToString { "${it.className.substringAfterLast('.')} ${it.problem}" })
        }
    }

    override fun read(withBattery: Boolean): VehicleReading? {
        val speedKmh = number(speed, "getCurrentSpeed")?.let { VehicleValues.speedKmh(it.toDouble()) }
        val gear = number(gearbox, "getGearboxAutoModeType")?.let { VehicleGear.fromByd(it.toInt()) }
        var battery: Float? = null
        var range: Int? = null
        if (withBattery) {
            battery = number(statistic, "getElecPercentageValue")?.let { VehicleValues.batteryPercent(it.toDouble()) }
            range = number(statistic, "getElecDrivingRangeValue")?.let { VehicleValues.rangeKm(it.toInt()) }
        }
        val headlights = headlights()
        val reading = VehicleReading(speedKmh, gear, battery, range, headlights, SystemClock.elapsedRealtime())
        // A light read alone proves nothing (a refused call can answer 0, which reads as "off").
        if (speedKmh == null && gear == null && battery == null && range == null) return null
        return reading.also { lastReading = it }
    }

    /** Low beam or side lights on. Constants are taken from the class itself where it has them. */
    private fun headlights(): Boolean? {
        val instance = light.instance ?: return null
        val lowBeam = constant(instance, "LIGHT_LOW_BEAM", 2)
        val side = constant(instance, "LIGHT_SIDE", 1)
        val low = number(light, "getLightStatus", lowBeam)?.let { VehicleValues.lightOn(it.toInt()) }
        val position = number(light, "getLightStatus", side)?.let { VehicleValues.lightOn(it.toInt()) }
        return when {
            low == true || position == true -> true
            low == false && position != null -> false
            else -> low ?: position
        }
    }

    private fun constant(instance: Any, name: String, fallback: Int): Int =
        runCatching { instance.javaClass.getField(name).getInt(null) }.getOrDefault(fallback)

    /** Calls a numeric getter; null when the class, the method or the permission is missing. */
    private fun number(device: Device, method: String, vararg args: Int): Number? {
        val instance = device.instance ?: return null
        val call = if (args.isEmpty()) method else "$method(${args.joinToString()})"
        return try {
            val m: Method = if (args.isEmpty()) instance.javaClass.getMethod(method)
                else instance.javaClass.getMethod(method, *Array(args.size) { Int::class.javaPrimitiveType!! })
            val value = m.invoke(instance, *args.toTypedArray()) as? Number
            device.lastRaw[call] = value?.toString() ?: "no number"
            value
        } catch (t: Throwable) {
            val why = VehicleText.of(t)
            device.lastRaw[call] = "refused: $why"
            if (logged.add(call)) {
                AppLog.i("Vehicle data: $label ${device.className.substringAfterLast('.')}.$call refused: $why")
            }
            null
        }
    }

    override fun describe(): List<String> {
        val out = mutableListOf("$label (android.hardware.bydauto, read permissions are signature-level):")
        for (device in devices) {
            val name = device.className.substringAfterLast('.')
            out += "  $name: " + when {
                device.problem != null -> device.problem!!
                device.lastRaw.isEmpty() -> "found, not read yet"
                else -> device.lastRaw.entries.joinToString { (m, v) -> "$m=${VehicleText.clean(v)}" }
            }
        }
        out += "  last plausible reading: " + (lastReading?.describe() ?: "none")
        return out
    }
}
