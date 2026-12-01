package com.andrerinas.openheadunit.utils

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.aap.WirelessScopePolicy
import com.andrerinas.openheadunit.utils.WirelessStatus.Problem

/**
 * The conditions native wireless needs that the driver can see and fix, checked before anything is
 * tried. Each of these used to fail only in the log: Wi-Fi Direct with Location off on Android 12
 * fails its group creation as an "internal error", a missing permission stops the Bluetooth
 * listener with one log line, and a car hotspot route with no saved name waits a minute and gives up.
 */
object WirelessPreflight {

    /** Native wireless routes, matching Settings.nativeApTransport. */
    const val ROUTE_WIFI_DIRECT = 0
    const val ROUTE_CAR_HOTSPOT = 1
    const val ROUTE_APP_HOTSPOT = 2

    data class Inputs(
        val sdk: Int,
        val nativeMode: Boolean,
        val wirelessAllowed: Boolean,
        val route: Int,
        val bluetoothPresent: Boolean,
        val bluetoothOn: Boolean,
        val bluetoothConnectGranted: Boolean,
        val wifiOn: Boolean,
        val fineLocationGranted: Boolean,
        val locationOn: Boolean,
        val nearbyWifiGranted: Boolean,
        val wifiDirectSupported: Boolean,
        val carHotspotNameSaved: Boolean,
    )

    /** Pure: what stands in the way, most basic first. */
    fun decide(i: Inputs): List<Problem> {
        if (!i.nativeMode) return emptyList()
        if (!i.wirelessAllowed) return listOf(Problem.WIRELESS_OFF_IN_SETTINGS)
        val found = mutableListOf<Problem>()
        if (i.bluetoothPresent && !i.bluetoothOn) found += Problem.BLUETOOTH_OFF
        if (i.sdk >= 31 && !i.bluetoothConnectGranted) found += Problem.BLUETOOTH_PERMISSION
        when (i.route) {
            ROUTE_CAR_HOTSPOT -> if (!i.carHotspotNameSaved) found += Problem.CAR_HOTSPOT_NOT_SAVED
            else -> {
                // Wi-Fi Direct rides on the Wi-Fi client; the app's own hotspot does not need it on.
                if (i.route == ROUTE_WIFI_DIRECT && !i.wifiOn) found += Problem.WIFI_OFF
                // Wi-Fi Direct being off or missing is reported by WifiDirectManager itself, which
                // sees the radio's P2P state; a preflight guess would only fight it.
                if (i.sdk >= 33) {
                    if (!i.nearbyWifiGranted) found += Problem.NEARBY_PERMISSION
                } else if (i.sdk >= 23) {
                    // Below Android 13 both Wi-Fi Direct and the app's own hotspot go through the
                    // location check: fine location granted *and* Location switched on.
                    if (!i.fineLocationGranted) found += Problem.LOCATION_PERMISSION
                    if (!i.locationOn) found += Problem.LOCATION_OFF
                }
            }
        }
        return found
    }

    /** Reads the unit and publishes the result to [WirelessStatus]. Safe to call often. */
    fun run(context: Context): List<Problem> {
        val found = try { decide(read(context)) } catch (e: Exception) {
            AppLog.w("WirelessPreflight: check failed: ${e.message}")
            return emptyList()
        }
        WirelessStatus.replacePreflight(found)
        return found
    }

    private fun read(context: Context): Inputs {
        val settings = Settings(context)
        val sdk = Build.VERSION.SDK_INT
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        val adapter = try {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (e: Exception) { null }
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val location = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locationOn = try {
            when {
                location == null -> false
                sdk >= 28 -> location.isLocationEnabled
                else -> location.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    location.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (e: Exception) { true } // unreadable is not a reason to nag
        return Inputs(
            sdk = sdk,
            nativeMode = settings.wifiConnectionMode == 3,
            wirelessAllowed = WirelessScopePolicy.allowsWireless(settings.connectionModes),
            route = settings.nativeApTransport,
            bluetoothPresent = adapter != null,
            bluetoothOn = try { adapter?.isEnabled == true } catch (e: Exception) { true },
            bluetoothConnectGranted = sdk < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT),
            wifiOn = try { wifi?.isWifiEnabled == true } catch (e: Exception) { true },
            fineLocationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION),
            locationOn = locationOn,
            nearbyWifiGranted = sdk < 33 || granted("android.permission.NEARBY_WIFI_DEVICES"),
            wifiDirectSupported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT),
            carHotspotNameSaved = settings.hotspotSsid.isNotBlank(),
        )
    }
}
