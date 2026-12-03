package com.andrerinas.openheadunit.vehicle

import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import kotlin.math.roundToInt

/**
 * What Android Auto is told about the car's motion, from what the car reports.
 *
 * Before real car data existed the head unit said "unrestricted" once, when the sensor channel
 * opened, and never again: Android Auto treated the car as parked for the whole drive. With a gear
 * and a speed it can be told the truth, as a car with Android Auto built in does.
 */
internal object DrivingStatePolicy {

    /** At or above this speed the car is moving, whatever the gear reads. */
    const val MOVING_KMH = 8f

    /** Without a gear, the car counts as stopped again only below this (hysteresis against GPS-like jitter). */
    const val STOPPED_KMH = 3f

    /**
     * Restrictions while driving: no video, no keyboard, no configuration, short messages. Voice
     * input is deliberately left allowed: it is the input meant for driving, and a head unit that
     * blocked it would leave the driver with none.
     */
    val RESTRICTED: Int =
        Sensors.SensorBatch.DrivingStatusData.Status.NO_VIDEO_VALUE or
            Sensors.SensorBatch.DrivingStatusData.Status.NO_KEYBOARD_INPUT_VALUE or
            Sensors.SensorBatch.DrivingStatusData.Status.NO_CONFIG_VALUE or
            Sensors.SensorBatch.DrivingStatusData.Status.LIMIT_MESSAGE_LEN_VALUE

    val UNRESTRICTED: Int = Sensors.SensorBatch.DrivingStatusData.Status.UNRESTRICTED_VALUE

    /**
     * Whether Android Auto should restrict, or null when nothing is known and nothing should be sent.
     *
     * - In P and not moving: unrestricted, the one state a car is parked in.
     * - Any other gear (R, N, D) restricts, even standing at a light, as most cars do.
     * - Moving fast enough restricts even in P: a gear read that lags is not a reason to unlock.
     * - Without a gear, speed decides with hysteresis; without either, the previous answer stands.
     */
    fun restricted(gear: VehicleGear?, speedKmh: Float?, previous: Boolean?): Boolean? {
        if (speedKmh != null && speedKmh >= MOVING_KMH) return true
        if (gear != null) return gear != VehicleGear.PARK
        if (speedKmh != null && speedKmh < STOPPED_KMH) return false
        // Between the two thresholds, or with nothing read at all: keep what was last said. A
        // first reading in the band counts as stopped, since it is below the moving threshold.
        return previous ?: if (speedKmh != null) false else null
    }

    fun drivingStatus(restricted: Boolean): Int = if (restricted) RESTRICTED else UNRESTRICTED

    fun aaGear(gear: VehicleGear): Sensors.SensorBatch.GearData.GEAR = when (gear) {
        VehicleGear.PARK -> Sensors.SensorBatch.GearData.GEAR.PARK
        VehicleGear.REVERSE -> Sensors.SensorBatch.GearData.GEAR.REVERSE
        VehicleGear.NEUTRAL -> Sensors.SensorBatch.GearData.GEAR.NEUTRAL
        VehicleGear.DRIVE -> Sensors.SensorBatch.GearData.GEAR.DRIVE
    }

    /**
     * The parking brake as Android Auto's PARKING_BRAKE sensor: engaged exactly in P. BYD's park
     * lock holds the car in P and its electronic brake applies with it, and other head units derive
     * the brake from P the same way; no BYD source readable without ADB reports the brake itself.
     */
    fun parkingBrake(gear: VehicleGear): Boolean = gear == VehicleGear.PARK

    /**
     * Speed for SpeedData field 1. The local proto names it speed_e6, but the wire unit is
     * metres per second times 1000 (speed_e3 in other Android Auto protocol definitions, and the
     * same unit LocationUpdateEvent already sends).
     */
    fun speedE3(kmh: Float): Int = (kmh / 3.6f * 1000f).roundToInt()
}
