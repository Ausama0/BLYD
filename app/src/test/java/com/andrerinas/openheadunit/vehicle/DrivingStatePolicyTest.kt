package com.andrerinas.openheadunit.vehicle

import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingStatePolicyTest {

    private fun restricted(gear: VehicleGear?, speed: Float?, previous: Boolean? = null) =
        DrivingStatePolicy.restricted(gear, speed, previous)

    @Test
    fun `parked in P is the only unrestricted gear`() {
        assertEquals(false, restricted(VehicleGear.PARK, 0f))
        assertEquals(false, restricted(VehicleGear.PARK, null))
        assertEquals(true, restricted(VehicleGear.DRIVE, 0f))
        assertEquals(true, restricted(VehicleGear.REVERSE, 2f))
        assertEquals(true, restricted(VehicleGear.NEUTRAL, null))
    }

    @Test
    fun `moving restricts even when the gear still reads P`() {
        assertEquals(true, restricted(VehicleGear.PARK, DrivingStatePolicy.MOVING_KMH))
        assertEquals(true, restricted(VehicleGear.PARK, 50f, previous = false))
    }

    @Test
    fun `without a gear speed decides with hysteresis`() {
        assertEquals(true, restricted(null, 30f))
        assertEquals(false, restricted(null, 0f))
        assertEquals(false, restricted(null, 2.9f, previous = true))
        // Between the thresholds the last answer stands.
        assertEquals(true, restricted(null, 5f, previous = true))
        assertEquals(false, restricted(null, 5f, previous = false))
        assertEquals(false, restricted(null, 5f, previous = null))
    }

    @Test
    fun `with nothing read nothing new is said`() {
        assertNull(restricted(null, null))
        assertEquals(true, restricted(null, null, previous = true))
    }

    @Test
    fun `restricted status keeps voice input allowed`() {
        val status = DrivingStatePolicy.drivingStatus(true)
        val voice = Sensors.SensorBatch.DrivingStatusData.Status.NO_VOICE_INPUT_VALUE
        assertEquals(0, status and voice)
        assertTrue(status and Sensors.SensorBatch.DrivingStatusData.Status.NO_VIDEO_VALUE != 0)
        assertTrue(status and Sensors.SensorBatch.DrivingStatusData.Status.NO_KEYBOARD_INPUT_VALUE != 0)
        assertEquals(27, status)
        assertEquals(0, DrivingStatePolicy.drivingStatus(false))
    }

    @Test
    fun `gears map to Android Auto's gear values`() {
        assertEquals(Sensors.SensorBatch.GearData.GEAR.PARK, DrivingStatePolicy.aaGear(VehicleGear.PARK))
        assertEquals(Sensors.SensorBatch.GearData.GEAR.REVERSE, DrivingStatePolicy.aaGear(VehicleGear.REVERSE))
        assertEquals(Sensors.SensorBatch.GearData.GEAR.NEUTRAL, DrivingStatePolicy.aaGear(VehicleGear.NEUTRAL))
        assertEquals(Sensors.SensorBatch.GearData.GEAR.DRIVE, DrivingStatePolicy.aaGear(VehicleGear.DRIVE))
        assertTrue(DrivingStatePolicy.parkingBrake(VehicleGear.PARK))
        assertFalse(DrivingStatePolicy.parkingBrake(VehicleGear.DRIVE))
    }

    @Test
    fun `speed is sent in millimetres per second`() {
        assertEquals(0, DrivingStatePolicy.speedE3(0f))
        assertEquals(10_000, DrivingStatePolicy.speedE3(36f))
        assertEquals(27_778, DrivingStatePolicy.speedE3(100f))
    }
}
