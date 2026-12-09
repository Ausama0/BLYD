package com.andrerinas.openheadunit.utils

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.WirelessStatus.Advice
import com.andrerinas.openheadunit.utils.WirelessStatus.Problem
import com.andrerinas.openheadunit.utils.WirelessStatus.Step

/** Words and fixes for [WirelessStatus], kept apart so the tracker stays free of Android resources. */
object WirelessStatusText {

    @StringRes
    fun of(step: Step): Int = when (step) {
        Step.LISTENING -> R.string.wireless_step_listening
        Step.NETWORK_READY -> R.string.wireless_step_network_ready
        Step.PHONE_ANSWERED -> R.string.wireless_step_phone_answered
        Step.PHONE_JOINED -> R.string.wireless_step_phone_joined
        Step.CONNECTED -> R.string.wireless_step_connected
    }

    @StringRes
    fun of(problem: Problem): Int = when (problem) {
        Problem.BLUETOOTH_OFF -> R.string.wireless_problem_bluetooth_off
        Problem.BLUETOOTH_PERMISSION -> R.string.wireless_problem_bluetooth_permission
        Problem.LOCATION_OFF -> R.string.wireless_problem_location_off
        Problem.LOCATION_PERMISSION -> R.string.wireless_problem_location_permission
        Problem.NEARBY_PERMISSION -> R.string.wireless_problem_nearby_permission
        Problem.WIFI_OFF -> R.string.wireless_problem_wifi_off
        Problem.WIFI_DIRECT_UNAVAILABLE -> R.string.wireless_problem_wifi_direct_unavailable
        Problem.WIFI_DIRECT_OTHER_APP -> R.string.wireless_problem_wifi_direct_other_app
        Problem.WIFI_DIRECT_CREATE_FAILED -> R.string.wireless_problem_wifi_direct_create_failed
        Problem.CAR_HOTSPOT_OFF -> R.string.wireless_problem_car_hotspot_off
        Problem.CAR_HOTSPOT_NOT_SAVED -> R.string.wireless_problem_car_hotspot_not_saved
        Problem.APP_HOTSPOT_REFUSED -> R.string.wireless_problem_app_hotspot_refused
        Problem.APP_HOTSPOT_BLOCKED -> R.string.wireless_problem_app_hotspot_blocked
        Problem.NO_NETWORK_FOR_PHONE -> R.string.wireless_problem_no_network_for_phone
        Problem.PHONE_JOIN_FAILED -> R.string.wireless_problem_phone_join_failed
        Problem.PHONE_NEVER_CONNECTED -> R.string.wireless_problem_phone_never_connected
        Problem.WIRELESS_OFF_IN_SETTINGS -> R.string.wireless_problem_wireless_off_in_settings
    }

    @StringRes
    fun of(advice: Advice): Int = when (advice) {
        Advice.CAR_WIFI_ON_24GHZ -> R.string.wireless_advice_car_wifi_24ghz
    }

    /** What the button under a piece of advice says. */
    @StringRes
    fun actionOf(advice: Advice): Int = when (advice) {
        Advice.CAR_WIFI_ON_24GHZ -> R.string.wireless_advice_open_wifi
    }

    /** Where that button sends the driver. */
    fun fixIntent(advice: Advice): Intent = when (advice) {
        Advice.CAR_WIFI_ON_24GHZ -> Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
    }

    /**
     * Where the Fix button sends the driver, or null when there is nothing to open. Permissions go
     * to the app's own page, where both Location and Nearby devices are one tap away.
     */
    fun fixIntent(problem: Problem, packageName: String): Intent? = when (problem) {
        Problem.LOCATION_OFF -> Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        Problem.WIFI_OFF, Problem.WIFI_DIRECT_UNAVAILABLE, Problem.WIFI_DIRECT_CREATE_FAILED ->
            Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
        Problem.BLUETOOTH_OFF -> Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
        Problem.BLUETOOTH_PERMISSION, Problem.LOCATION_PERMISSION, Problem.NEARBY_PERMISSION ->
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", packageName, null))
        else -> null
    }
}
