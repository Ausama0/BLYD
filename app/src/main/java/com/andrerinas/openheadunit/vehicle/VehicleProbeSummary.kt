package com.andrerinas.openheadunit.vehicle

/**
 * What a check of this car's data found, as kept in Settings.vehicleDataLastProbe for the settings
 * screen and for the switch's default.
 *
 * Stored as "" (never checked), "none:" (checked, nothing readable) or "<source>:<items>" such as
 * "ts:speed,gear,battery".
 */
internal data class VehicleProbeSummary(
    val source: String?,
    val speed: Boolean = false,
    val gear: Boolean = false,
    val battery: Boolean = false,
) {
    val checked: Boolean get() = source != null

    /** Speed or gear: what Android Auto's driving sensors are made from. */
    val drivingData: Boolean get() = source != null && source != NONE && (speed || gear)

    fun encode(): String = when (source) {
        null -> ""
        else -> "$source:" + listOfNotNull(
            SPEED.takeIf { speed }, GEAR.takeIf { gear }, BATTERY.takeIf { battery },
        ).joinToString(",")
    }

    companion object {
        const val NONE = "none"
        private const val SPEED = "speed"
        private const val GEAR = "gear"
        private const val BATTERY = "battery"

        val NOT_CHECKED = VehicleProbeSummary(null)
        val NOTHING_FOUND = VehicleProbeSummary(NONE)

        fun parse(text: String?): VehicleProbeSummary {
            if (text.isNullOrEmpty()) return NOT_CHECKED
            val source = text.substringBefore(':').ifEmpty { return NOT_CHECKED }
            val items = text.substringAfter(':', "").split(',').map { it.trim() }.toSet()
            return VehicleProbeSummary(source, SPEED in items, GEAR in items, BATTERY in items)
        }

        fun of(sourceKey: String, reading: VehicleReading?): VehicleProbeSummary =
            if (reading == null || !reading.verifies) NOTHING_FOUND
            else VehicleProbeSummary(sourceKey, reading.speedKmh != null, reading.gear != null, reading.batteryPercent != null)

        /**
         * What to store after a check. A find is kept when a later check comes up empty: a car
         * adapter still starting when the phone connected must not switch the feature's default off
         * for good. Each session still uses only a source verified in that session.
         */
        fun merge(previous: String?, latest: VehicleProbeSummary): String {
            if (latest.drivingData) return latest.encode()
            val before = parse(previous)
            return if (before.drivingData) before.encode() else latest.encode()
        }
    }
}
