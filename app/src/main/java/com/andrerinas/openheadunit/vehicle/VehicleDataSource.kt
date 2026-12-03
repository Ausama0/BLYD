package com.andrerinas.openheadunit.vehicle

import android.content.Context

/**
 * A way of reading the car. Every call is made on VehicleDataHub's own thread, never the main
 * thread; a source that is missing or refused answers null and says why in [describe].
 */
internal interface VehicleDataSource {
    /** Short key stored in the probe summary ("ts", "sdk"). */
    val key: String

    /** Name for logs and the report. */
    val label: String

    /** Starts whatever the source needs (a binding, a class lookup). Returns at once; safe to call again. */
    fun open(context: Context)

    /** Still connecting after [open]: worth waiting a moment for before calling it unreadable. */
    val pending: Boolean

    /** One reading, or null when the source cannot answer now. Battery and range only when [withBattery]. */
    fun read(withBattery: Boolean): VehicleReading?

    /** Report lines: what was found, what was refused and why. Never names a person or a network. */
    fun describe(): List<String>
}
