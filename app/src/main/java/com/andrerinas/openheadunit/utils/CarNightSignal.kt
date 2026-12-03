package com.andrerinas.openheadunit.utils

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources

/**
 * Day or night for the "car headlight signal" night-mode choice, from whichever car signal exists.
 *
 * That choice reads `Settings.System car_mode`, which many aftermarket head units set from the ILL+
 * headlight wire. BYD DiLink has no such key, so on a BYD the choice used to keep its first answer
 * for the whole drive. In order, it now also follows:
 *  1. the headlights, where a vehicle data source reports them (vehicle/VehicleDataHub);
 *  2. the car's own day/night theme, as Android's night mode. BYD's theme changes Android's
 *     configuration (DiPlay follows BYD day/night the same way), and no permission is needed.
 */
internal object CarNightSignal {

    enum class Source(val label: String) {
        CAR_MODE_KEY("Settings.System car_mode (ILL+)"),
        HEADLIGHTS("the car's headlights"),
        CAR_THEME("the car's day/night theme"),
    }

    data class Result(val isNight: Boolean, val source: Source)

    /**
     * [carMode] is the car_mode key's value, or negative when the key is absent; [headlights] a fresh
     * headlight reading or null; [systemNight] Android's day/night or null when undefined.
     */
    fun resolve(carMode: Int, headlights: Boolean?, systemNight: Boolean?): Result? = when {
        carMode >= 0 -> Result(carMode != 0, Source.CAR_MODE_KEY)
        headlights != null -> Result(headlights, Source.HEADLIGHTS)
        systemNight != null -> Result(systemNight, Source.CAR_THEME)
        else -> null
    }

    /**
     * Android's day/night: an explicit night mode set on the system wins; with automatic or custom
     * night mode, the configuration says what is in force now. Null when neither says.
     */
    fun systemNight(uiModeManagerMode: Int?, configurationUiMode: Int?): Boolean? {
        when (uiModeManagerMode) {
            UiModeManager.MODE_NIGHT_YES -> return true
            UiModeManager.MODE_NIGHT_NO -> return false
        }
        return when (configurationUiMode?.and(Configuration.UI_MODE_NIGHT_MASK)) {
            Configuration.UI_MODE_NIGHT_YES -> true
            Configuration.UI_MODE_NIGHT_NO -> false
            else -> null
        }
    }

    /**
     * The system's own configuration, not this app's: the app's screens may be forced dark by its
     * theme setting, which must not decide Android Auto's night mode.
     */
    fun readSystemNight(context: Context): Boolean? = systemNight(
        runCatching { (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.nightMode }.getOrNull(),
        runCatching { Resources.getSystem().configuration.uiMode }.getOrNull(),
    )

    /** For the report: the raw inputs, so a car's answer can be read back. */
    fun describe(context: Context): String {
        val mode = runCatching { (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.nightMode }.getOrNull()
        val config = runCatching { Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }.getOrNull()
        val modeName = when (mode) {
            UiModeManager.MODE_NIGHT_YES -> "night"
            UiModeManager.MODE_NIGHT_NO -> "day"
            UiModeManager.MODE_NIGHT_AUTO -> "automatic"
            null -> "unreadable"
            else -> "other($mode)"
        }
        val configName = when (config) {
            Configuration.UI_MODE_NIGHT_YES -> "night"
            Configuration.UI_MODE_NIGHT_NO -> "day"
            null -> "unreadable"
            else -> "undefined"
        }
        return "system night mode=$modeName, configuration now=$configName"
    }
}
