package com.andrerinas.openheadunit.aap.protocol.messages

import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleSensorEventsTest {

    private fun batch(event: SensorEvent): Sensors.SensorBatch =
        event.parse(Sensors.SensorBatch.newBuilder()).build()

    @Test
    fun `speed goes out as sensor 3 in field 1`() {
        val event = CarSpeedEvent(10_000)
        assertEquals(Sensors.SensorType.CAR_SPEED_VALUE, event.sensorType)
        assertEquals(Channel.ID_SEN, event.channel)
        assertEquals(Sensors.SensorsMsgType.SENSOR_EVENT_VALUE, event.type)
        assertEquals(10_000, batch(event).getSpeedData(0).speedE6)
    }

    @Test
    fun `gear, brake and driving status carry their values`() {
        val gear = GearEvent(Sensors.SensorBatch.GearData.GEAR.PARK)
        assertEquals(Sensors.SensorType.GEAR_VALUE, gear.sensorType)
        assertEquals(Sensors.SensorBatch.GearData.GEAR.PARK, batch(gear).getGearData(0).gear)

        val brake = ParkingBrakeEvent(true)
        assertEquals(Sensors.SensorType.PARKING_BRAKE_VALUE, brake.sensorType)
        assertTrue(batch(brake).getParkingbrakeData(0).isEngaged)

        val status = DrivingStatusSensorEvent(27)
        assertEquals(Sensors.SensorType.DRIVING_STATUS_VALUE, status.sensorType)
        assertEquals(27, batch(status).getDrivingStatus(0).status)
    }
}
