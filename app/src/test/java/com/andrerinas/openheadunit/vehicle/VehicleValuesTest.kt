package com.andrerinas.openheadunit.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleValuesTest {

    @Test
    fun `BYD gear numbers map to the selector`() {
        assertEquals(VehicleGear.PARK, VehicleGear.fromByd(1))
        assertEquals(VehicleGear.REVERSE, VehicleGear.fromByd(2))
        assertEquals(VehicleGear.NEUTRAL, VehicleGear.fromByd(3))
        assertEquals(VehicleGear.DRIVE, VehicleGear.fromByd(4))
        assertEquals(VehicleGear.DRIVE, VehicleGear.fromByd(5)) // M
        assertEquals(VehicleGear.DRIVE, VehicleGear.fromByd(6)) // S
        for (noReading in listOf(0, 7, -1, 65535, -10011, Int.MIN_VALUE)) assertNull(VehicleGear.fromByd(noReading))
    }

    @Test
    fun `implausible raw values are no reading`() {
        assertEquals(42.5f, VehicleValues.speedKmh(42.5))
        assertNull(VehicleValues.speedKmh(-1.0))
        assertNull(VehicleValues.speedKmh(Double.NaN))
        assertNull(VehicleValues.speedKmh(Float.POSITIVE_INFINITY))
        assertNull(VehicleValues.speedKmh(301.0))
        assertEquals(54f, VehicleValues.batteryPercent(54))
        assertNull(VehicleValues.batteryPercent(101))
        assertNull(VehicleValues.batteryPercent(255))
        assertEquals(320, VehicleValues.rangeKm(320))
        assertNull(VehicleValues.rangeKm(65535))
        assertNull(VehicleValues.rangeKm(-10011))
        assertEquals(true, VehicleValues.lightOn(1))
        assertEquals(false, VehicleValues.lightOn(0))
        assertNull(VehicleValues.lightOn(65535))
    }

    @Test
    fun `a reading verifies a source only with a gear or a clear speed`() {
        assertTrue(VehicleReading(gear = VehicleGear.PARK).verifies)
        assertTrue(VehicleReading(speedKmh = 12f).verifies)
        // A refused call can answer 0, which looks like standing still.
        assertFalse(VehicleReading(speedKmh = 0f).verifies)
        assertFalse(VehicleReading(batteryPercent = 50f, rangeKm = 200).verifies)
    }

    @Test
    fun `report text masks words a report would drop the line for`() {
        assertEquals("Binder call failed: […] mismatch", VehicleText.clean("Binder call failed: token mismatch"))
        assertEquals("no […] here", VehicleText.mask("no PAYLOAD here"))
        assertEquals(300, VehicleText.clean("x".repeat(500)).length)
        assertEquals("", VehicleText.clean(null))
    }

    @Test
    fun `probe summary round trips and keeps a find`() {
        val found = VehicleProbeSummary("ts", speed = true, gear = true, battery = true)
        assertEquals("ts:speed,gear,battery", found.encode())
        assertEquals(found, VehicleProbeSummary.parse("ts:speed,gear,battery"))
        assertTrue(found.drivingData)

        assertEquals(VehicleProbeSummary.NOT_CHECKED, VehicleProbeSummary.parse(""))
        assertEquals(VehicleProbeSummary.NOT_CHECKED, VehicleProbeSummary.parse(null))
        assertFalse(VehicleProbeSummary.NOT_CHECKED.checked)
        assertEquals("none:", VehicleProbeSummary.NOTHING_FOUND.encode())
        assertTrue(VehicleProbeSummary.parse("none:").checked)
        assertFalse(VehicleProbeSummary.parse("none:").drivingData)
        assertFalse(VehicleProbeSummary.parse("ts:battery").drivingData)

        // A later empty check does not erase an earlier find; a later find replaces it.
        assertEquals("ts:speed,gear,battery", VehicleProbeSummary.merge("ts:speed,gear,battery", VehicleProbeSummary.NOTHING_FOUND))
        assertEquals("none:", VehicleProbeSummary.merge("", VehicleProbeSummary.NOTHING_FOUND))
        assertEquals("sdk:gear", VehicleProbeSummary.merge("ts:speed,gear", VehicleProbeSummary("sdk", gear = true)))
    }

    @Test
    fun `summary of a reading`() {
        assertEquals(VehicleProbeSummary.NOTHING_FOUND, VehicleProbeSummary.of("ts", null))
        assertEquals(VehicleProbeSummary.NOTHING_FOUND, VehicleProbeSummary.of("ts", VehicleReading(speedKmh = 0f)))
        assertEquals("ts:speed,gear", VehicleProbeSummary.of("ts", VehicleReading(0f, VehicleGear.PARK)).encode())
    }
}
