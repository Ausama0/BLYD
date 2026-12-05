package com.andrerinas.openheadunit.utils

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AppOpsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.andrerinas.openheadunit.utils.WirelessSetupLabels.yesNo

/**
 * Read-only snapshot, for the diagnostic report, of everything the wireless route depends on:
 * which unit this is, how the app is set up, what it is allowed to do, and what Bluetooth and WiFi
 * look like when the report is saved.
 *
 * It exists for units where USB Android Auto works and wireless never connects (BYD DiLink 5.0 on
 * Android 12), where one report has to say which stage stops: a permission, location being off,
 * no bonded phone, a hotspot the app cannot read, or a name a phone cannot match.
 *
 * Every value is read on its own and a failure prints "unreadable" instead of ending the report.
 * Saved hotspot names and keys are never printed, only whether they exist and what shape they have.
 * Bonded devices are numbered, never named.
 */
internal object WirelessSetupProbe {

    /** BYD's own software version, separate from the Android build. */
    private const val BYD_SOFTWARE_VERSION = "apps.setting.product.outswver"

    /** Enough for a car; a list longer than this is a finding on its own. */
    private const val MAX_BONDED_LISTED = 10

    fun report(context: Context, settings: Settings): List<String> {
        val out = mutableListOf<String>()
        section(out, "Unit") { unitLines() }
        section(out, "Settings") { settingLines(context, settings) }
        section(out, "Permissions and location") { permissionLines(context) }
        section(out, "Bluetooth") { bluetoothLines(context, settings) }
        section(out, "WiFi") { wifiLines(context) }
        section(out, "Audio and process") { audioAndProcessLines(context) }
        return out
    }

    private fun section(out: MutableList<String>, title: String, block: () -> List<String>) {
        out += "[$title]"
        val lines = try {
            block().ifEmpty { listOf("(none)") }
        } catch (t: Throwable) {
            listOf("unreadable (${t.javaClass.simpleName})")
        }
        out += lines.map { "  $it" }
    }

    /** "label: value", or "label: unreadable (Why)" when reading the value throws. */
    private fun read(label: String, block: () -> Any?): String {
        val value = try {
            block()?.toString() ?: "unknown"
        } catch (t: Throwable) {
            "unreadable (${t.javaClass.simpleName})"
        }
        return "$label: $value"
    }

    private fun unitLines(): List<String> = listOf(
        read("Fingerprint") { Build.FINGERPRINT },
        read("Product") { Build.PRODUCT },
        read("Board") { Build.BOARD },
        read("Hardware") { Build.HARDWARE },
        read("BYD software version ($BYD_SOFTWARE_VERSION)") {
            // The utils wrapper calls android.os.SystemProperties.get by reflection and answers
            // null when that fails.
            val value = SystemProperties.get(BYD_SOFTWARE_VERSION)
            when {
                value == null -> "unreadable"
                value.isEmpty() -> "not set"
                else -> value
            }
        },
    )

    private fun settingLines(context: Context, settings: Settings): List<String> = listOf(
        read("Connection types") { WirelessSetupLabels.connectionModes(settings.connectionModes.map { it.key }) },
        read("Wireless mode") { WirelessSetupLabels.wirelessMode(settings.wifiConnectionMode) },
        read("Native AA network") { WirelessSetupLabels.nativeTransport(settings.nativeApTransport) },
        read("Hotspot name saved") { WirelessSetupLabels.hotspotName(settings.hotspotSsid) },
        read("Hotspot network key saved") {
            val key = settings.hotspotPassword
            val text = WirelessSetupLabels.hotspotKey(key)
            // SoftApCredentialsPolicy: a saved name with no saved key sends an open network.
            if (key.isEmpty() && settings.hotspotSsid.isNotEmpty()) "$text — with a saved name the phone is sent no key" else text
        },
        read("System hotspot config readable by the app") {
            val config = HotspotConfigReader.getSystemHotspotConfig(context)
            if (config == null || config.first.isEmpty()) {
                "no"
            } else {
                val name = WirelessSetupLabels.hotspotName(config.first).removePrefix("yes, ")
                val key = if (config.second.isEmpty()) "none (open network)"
                    else WirelessSetupLabels.hotspotKey(config.second).removePrefix("yes, ")
                "yes; name $name; key $key"
            }
        },
        read("Static BSSID set") { if (WirelessSetupLabels.staticBssidSet(settings.staticBSSID)) "yes" else "no (Auto)" },
        read("WiFi version exchange (Type 4)") { yesNo(settings.nativeWifiVersionExchange) },
        read("Hotspot auto-enable") { yesNo(settings.autoEnableHotspot) },
        read("Hotspot interface") { settings.hotspotInterface.ifEmpty { "auto" } },
        read("Hotspot learned limits") {
            "start leaves no address=${yesNo(settings.hotspotStartLeavesNoAddress)}; " +
                "switching off unsafe=${yesNo(settings.hotspotTeardownProvenUnsafe)}"
        },
        read("Music through car Bluetooth") { yesNo(settings.musicViaBluetooth) },
        read("Auto Start Bluetooth devices") { settings.autoStartBluetoothDeviceMacs.size },
        read("Bluetooth service") {
            "${settings.bluetoothManagerServiceName.ifEmpty { "bluetooth_manager" }}; " +
                "secondary set by hand=${yesNo(settings.manualSecondaryBluetoothServiceName.isNotEmpty())}"
        },
        read("Log level") { settings.exporterLogLevel },
        // Two phone-link apps running at once compete for the phone and for Wi-Fi Direct.
        read("Other phone-link apps installed") { InstalledPhoneLinkApps.describe(context) },
        read("Routes held to 720p / 30 fps after the phone refused more") {
            com.andrerinas.openheadunit.aap.WirelessVideoFallback.attach(context)
            com.andrerinas.openheadunit.aap.WirelessVideoFallback.describe()
        },
        // BLYD 1.0.7: the app hotspot's faster connection, direct display path and 60 fps offer,
        // and what each of them has learned on this unit.
        read("App hotspot boost") {
            com.andrerinas.openheadunit.aap.HotspotPicturePolicy.attach(context)
            val learned = settings.hotspotQuickLearned
            val pace = com.andrerinas.openheadunit.aap.HandoffPace.choose(
                appHotspot = true, boost = settings.appHotspotBoost, learned = learned,
                nowMs = System.currentTimeMillis(),
            )
            val direct = when (settings.hotspotDirectDisplay) {
                com.andrerinas.openheadunit.view.ProjectionRendererPolicy.DIRECT_CONFIRMED -> "confirmed"
                com.andrerinas.openheadunit.view.ProjectionRendererPolicy.DIRECT_REFUSED -> "given up (shows nothing)"
                else -> "not answered yet (${settings.hotspotDirectUnanswered} sessions)"
            }
            "${if (settings.appHotspotBoost) "on" else "off"}; pace ${pace.label} " +
                "(${learned.strikes} quick misses the steady pace made good, quick pace " +
                "${if (learned.proven) "has landed" else "has not landed yet"} on this car); direct display $direct; " +
                "picture ${com.andrerinas.openheadunit.aap.HotspotPicturePolicy.describe()}"
        },
    )

    private fun permissionLines(context: Context): List<String> {
        fun granted(permission: String, minSdk: Int = 1): String =
            if (Build.VERSION.SDK_INT < minSdk) "n/a below API $minSdk"
            else yesNo(ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED)
        return listOf(
            read("BLUETOOTH_CONNECT") { granted(Manifest.permission.BLUETOOTH_CONNECT, Build.VERSION_CODES.S) },
            read("BLUETOOTH_SCAN") { granted(Manifest.permission.BLUETOOTH_SCAN, Build.VERSION_CODES.S) },
            read("NEARBY_WIFI_DEVICES") { granted(Manifest.permission.NEARBY_WIFI_DEVICES, Build.VERSION_CODES.TIRAMISU) },
            read("ACCESS_FINE_LOCATION") { granted(Manifest.permission.ACCESS_FINE_LOCATION) },
            read("ACCESS_COARSE_LOCATION") { granted(Manifest.permission.ACCESS_COARSE_LOCATION) },
            read("POST_NOTIFICATIONS") { granted(Manifest.permission.POST_NOTIFICATIONS, Build.VERSION_CODES.TIRAMISU) },
            read("SYSTEM_ALERT_WINDOW") { overlay(context) },
            read("Location services on") {
                val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                if (manager == null) "unreadable (no LocationManager)"
                else yesNo(LocationManagerCompat.isLocationEnabled(manager))
            },
            read("Fine location app-op") { fineLocationAppOp(context) },
        )
    }

    private fun overlay(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return "yes (granted at install below API 23)"
        val canDraw = android.provider.Settings.canDrawOverlays(context)
        // Some head units answer canDrawOverlays wrongly; the app's own check also asks app-ops.
        val appCheck = AppPermissions.isOverlayGranted(context)
        return if (canDraw == appCheck) yesNo(canDraw) else "${yesNo(canDraw)} (app-op check says ${yesNo(appCheck)})"
    }

    @Suppress("DEPRECATION")
    private fun fineLocationAppOp(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) return "n/a below API 19"
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return "unreadable (no AppOpsManager)"
        val uid = android.os.Process.myUid()
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_FINE_LOCATION, uid, context.packageName)
        } else {
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_FINE_LOCATION, uid, context.packageName)
        }
        return WirelessSetupLabels.appOpMode(mode)
    }

    @SuppressLint("MissingPermission")
    private fun bluetoothLines(context: Context, settings: Settings): List<String> {
        val out = mutableListOf<String>()
        val adapter: BluetoothAdapter? = try {
            BluetoothHelper.getBluetoothAdapter(context)
        } catch (t: Throwable) {
            out += "Adapter: unreadable (${t.javaClass.simpleName})"
            null
        }
        if (adapter != null) {
            out += "Adapter present: yes"
            out += read("Bluetooth on") { yesNo(adapter.isEnabled) }
            // The adapter name goes through the report filter, which hides a saved hotspot name
            // or key and masks an address, should the car's name hold one.
            val nameLine = read("Adapter name") { adapter.name ?: "none" }
            out += DiagnosticReportRedactor.redact(nameLine, settings.hotspotSsid, settings.hotspotPassword)
                ?: "Adapter name: [hidden]"
            out += bondedDevices(adapter, settings)
        } else if (out.isEmpty()) {
            out += "Adapter present: no"
        }
        out += read("Hands-free link (HFP) up") { yesNo(BluetoothHelper.handsFreeLinkState(context)) }
        out += read("Media link (A2DP) up") { yesNo(BluetoothHelper.a2dpMediaLinkState(context)) }
        out += read("External Bluetooth module") { BluetoothHelper.externalBtEvidence ?: "no evidence" }
        return out
    }

    @SuppressLint("MissingPermission")
    private fun bondedDevices(adapter: BluetoothAdapter, settings: Settings): List<String> {
        val devices = try {
            adapter.bondedDevices?.toList().orEmpty()
        } catch (t: Throwable) {
            return listOf("Bonded devices: unreadable (${t.javaClass.simpleName})")
        }
        val autoStart: Set<String> = try {
            settings.autoStartBluetoothDeviceMacs.map { it.uppercase() }.toSet()
        } catch (t: Throwable) {
            emptySet<String>()
        }
        val out = mutableListOf("Bonded devices: ${devices.size}")
        devices.take(MAX_BONDED_LISTED).forEachIndexed { index, device ->
            out += "  phone ${index + 1}: ${describe(device, autoStart)}"
        }
        if (devices.size > MAX_BONDED_LISTED) out += "  ... and ${devices.size - MAX_BONDED_LISTED} more"
        return out
    }

    /** Class, type, bond state and links of one bonded device; never its name or address. */
    @SuppressLint("MissingPermission")
    private fun describe(device: BluetoothDevice, autoStart: Set<String>): String {
        fun attempt(block: () -> String): String = try { block() } catch (t: Throwable) { "unreadable" }
        val parts = mutableListOf<String>()
        parts += "class=" + attempt { WirelessSetupLabels.majorClass(device.bluetoothClass?.majorDeviceClass) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            parts += "type=" + attempt { WirelessSetupLabels.deviceType(device.type) }
        }
        parts += "bond=" + attempt { WirelessSetupLabels.bondState(device.bondState) }
        // Hidden isConnected(); left out when this ROM will not answer.
        BluetoothHelper.deviceConnectionState(device)?.let { parts += "connected=${yesNo(it)}" }
        parts += "auto-start=" + attempt { yesNo((device.address ?: "").uppercase() in autoStart) }
        return parts.joinToString(", ")
    }

    private fun wifiLines(context: Context): List<String> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return listOf(
            read("WiFi on") { wifi?.let { yesNo(it.isWifiEnabled) } ?: "unreadable (no WifiManager)" },
            read("WiFi Direct (P2P) supported") {
                yesNo(context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT))
            },
            read("5 GHz supported") {
                when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP -> "n/a below API 21"
                    wifi == null -> "unreadable (no WifiManager)"
                    else -> yesNo(wifi.is5GHzBandSupported())
                }
            },
            read("System hotspot") { SoftApStateReader.read(context) },
            // The channel the car's own Wi-Fi is joined on decides where a Wi-Fi Direct group and
            // the app hotspot can go: a radio that holds one channel at a time shares it.
            read("Car's own Wi-Fi joined on") {
                @Suppress("DEPRECATION")
                val info = wifi?.connectionInfo
                when {
                    wifi == null -> "unreadable (no WifiManager)"
                    info == null || info.supplicantState != android.net.wifi.SupplicantState.COMPLETED -> "not joined to a network"
                    info.frequency <= 0 -> "a network, channel unreadable"
                    else -> "${info.frequency} MHz (${if (info.frequency > 4000) "5 GHz" else "2.4 GHz"})"
                }
            },
        )
    }

    private fun audioAndProcessLines(context: Context): List<String> = listOf(
        read("Audio mode") {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audio?.let { WirelessSetupLabels.audioMode(it.mode) } ?: "unreadable (no AudioManager)"
        },
        read("Process importance") {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            WirelessSetupLabels.importance(info.importance)
        },
    )
}
