package com.andrerinas.openheadunit.aap.protocol.messages

import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import com.google.protobuf.Message

/*
 * Sensor events made from the car's own data (vehicle/VehicleDataHub). They are SensorEvents, so
 * AapTransport sends each one only after the phone has started that sensor.
 */

/** Vehicle speed. [speedE3] is metres per second times 1000 (see DrivingStatePolicy.speedE3). */
class CarSpeedEvent(speedE3: Int)
    : SensorEvent(Sensors.SensorType.CAR_SPEED_VALUE, makeProto(speedE3)) {
    companion object {
        private fun makeProto(speedE3: Int): Message = Sensors.SensorBatch.newBuilder()
            .addSpeedData(Sensors.SensorBatch.SpeedData.newBuilder().setSpeedE6(speedE3))
            .build()
    }
}

/** The gear selector. */
class GearEvent(gear: Sensors.SensorBatch.GearData.GEAR)
    : SensorEvent(Sensors.SensorType.GEAR_VALUE, makeProto(gear)) {
    companion object {
        private fun makeProto(gear: Sensors.SensorBatch.GearData.GEAR): Message = Sensors.SensorBatch.newBuilder()
            .addGearData(Sensors.SensorBatch.GearData.newBuilder().setGear(gear))
            .build()
    }
}

/** The parking brake. */
class ParkingBrakeEvent(engaged: Boolean)
    : SensorEvent(Sensors.SensorType.PARKING_BRAKE_VALUE, makeProto(engaged)) {
    companion object {
        private fun makeProto(engaged: Boolean): Message = Sensors.SensorBatch.newBuilder()
            .addParkingbrakeData(Sensors.SensorBatch.ParkingBrakeData.newBuilder().setIsEngaged(engaged))
            .build()
    }
}

/**
 * Driving status as a sensor update. DrivingStatusEvent sends the opening "unrestricted" when the
 * sensor channel opens, before the phone has started any sensor; this one follows the car after that.
 */
class DrivingStatusSensorEvent(status: Int)
    : SensorEvent(Sensors.SensorType.DRIVING_STATUS_VALUE, makeProto(status)) {
    companion object {
        private fun makeProto(status: Int): Message = Sensors.SensorBatch.newBuilder()
            .addDrivingStatus(Sensors.SensorBatch.DrivingStatusData.newBuilder().setStatus(status))
            .build()
    }
}
