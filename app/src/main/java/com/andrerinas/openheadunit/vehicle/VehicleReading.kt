package com.andrerinas.openheadunit.vehicle

/** The gear selector as Android Auto needs it. M and S (manual and sport) count as drive. */
internal enum class VehicleGear(val letter: String) {
    PARK("P"), REVERSE("R"), NEUTRAL("N"), DRIVE("D");

    companion object {
        /**
         * BYD's gear numbers: 1 P, 2 R, 3 N, 4 D, 5 M, 6 S. They are the car SDK's
         * GEARBOX_AUTO_MODE_* values and what the TS car adapter's getGear answers (1 = park on a
         * Sealion 7). Anything else, including the 0 the adapter can answer while charging and the
         * SDK's error codes, is no reading.
         */
        fun fromByd(value: Int): VehicleGear? = when (value) {
            1 -> PARK
            2 -> REVERSE
            3 -> NEUTRAL
            4, 5, 6 -> DRIVE
            else -> null
        }
    }
}

/** One read of the car. A null field is one this source could not give a plausible value for. */
internal data class VehicleReading(
    val speedKmh: Float? = null,
    val gear: VehicleGear? = null,
    val batteryPercent: Float? = null,
    val rangeKm: Int? = null,
    val headlightsOn: Boolean? = null,
    val atMs: Long = 0L,
) {
    /** What a source must give before BLYD relies on it: a gear, or a speed that is clearly not a default. */
    val verifies: Boolean get() = gear != null || (speedKmh != null && speedKmh >= 1f)

    fun describe(): String = listOf(
        "speed=" + (speedKmh?.let { "%.1f km/h".format(java.util.Locale.US, it) } ?: "none"),
        "gear=" + (gear?.letter ?: "none"),
        "battery=" + (batteryPercent?.let { "%.0f%%".format(java.util.Locale.US, it) } ?: "none"),
        "range=" + (rangeKm?.let { "$it km" } ?: "none"),
        "headlights=" + (headlightsOn?.let { if (it) "on" else "off" } ?: "none"),
    ).joinToString(" ")
}

/** Plausibility checks for raw values. Every source runs its numbers through these. */
internal object VehicleValues {
    /** The BYD SDK declares 0..282 km/h; anything outside 0..300, NaN or infinite is no reading. */
    fun speedKmh(raw: Double): Float? =
        raw.takeIf { !it.isNaN() && !it.isInfinite() && it >= 0.0 && it <= 300.0 }?.toFloat()

    fun speedKmh(raw: Float): Float? = speedKmh(raw.toDouble())

    /** Percent of charge. 0 is accepted: the read is still checked against the gear before use. */
    fun batteryPercent(raw: Double): Float? =
        raw.takeIf { !it.isNaN() && !it.isInfinite() && it >= 0.0 && it <= 100.0 }?.toFloat()

    fun batteryPercent(raw: Int): Float? = batteryPercent(raw.toDouble())

    /** Kilometres of range; BYD's "no value" answers (65535, 0xFFFFF, negative codes) fall outside. */
    fun rangeKm(raw: Int): Int? = raw.takeIf { it in 0..2000 }

    /** BYD light state: 1 on, 0 off; anything else is no reading. */
    fun lightOn(raw: Int): Boolean? = when (raw) {
        1 -> true
        0 -> false
        else -> null
    }
}

/**
 * Text that goes into the log or the report. Exception messages come from other people's code, and
 * a line naming certain words is dropped from a report whole (DiagnosticReportRedactor), so those
 * words are masked here instead of losing the line.
 */
internal object VehicleText {
    private val masked = Regex("(?i)\\b(password|passphrase|psk|token|private.?key|payload|hex)\\b")

    fun clean(text: String?): String = mask(text ?: "").take(300)

    /** As [clean] without shortening, for report lines BLYD writes itself. */
    fun mask(text: String): String = text.replace(masked, "[…]")

    fun of(t: Throwable): String {
        val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        return clean(cause.javaClass.simpleName + (cause.message?.let { ": $it" } ?: ""))
    }
}
