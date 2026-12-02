package com.andrerinas.openheadunit.utils.report

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/** Whether the car can reach the internet before a report is sent. */
object InternetCheck {
    enum class State {
        /** No network at all, or none that offers the internet. */
        NONE,
        /**
         * A network is up but Android has not confirmed it reaches the internet. Some head units
         * never confirm it (their check address is blocked), so sending is still tried.
         */
        UNCONFIRMED,
        /** Android confirmed the network reaches the internet. */
        CONFIRMED,
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun state(context: Context): State {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return State.UNCONFIRMED
        return try {
            if (Build.VERSION.SDK_INT >= 23) {
                val network = manager.activeNetwork ?: return State.NONE
                val caps = manager.getNetworkCapabilities(network) ?: return State.NONE
                when {
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> State.NONE
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> State.CONFIRMED
                    else -> State.UNCONFIRMED
                }
            } else {
                if (manager.activeNetworkInfo?.isConnected == true) State.UNCONFIRMED else State.NONE
            }
        } catch (e: RuntimeException) {
            // A unit that will not say is given the benefit of the doubt; the upload itself will tell.
            State.UNCONFIRMED
        }
    }
}
