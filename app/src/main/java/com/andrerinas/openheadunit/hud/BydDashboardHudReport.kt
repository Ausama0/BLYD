package com.andrerinas.openheadunit.hud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import com.andrerinas.openheadunit.utils.Settings

/**
 * Read-only facts for the diagnostic report that decide whether the dashboard map and the windshield
 * HUD can work on a BYD unit, DiLink 5.0 in particular: every display with its size, density, flags,
 * type and owner, the display the map would use and why, the stock navigation receivers with their
 * versions and component state, and the HUD route in use. It looks things up only: it opens no
 * window, sends no broadcast, binds no service and writes nothing. Every section is isolated, so one
 * failure cannot hide the rest, and [lines] never throws.
 */
internal object BydDashboardHudReport {

    fun lines(context: Context): List<String> {
        return runCatching {
            if (!appliesHere()) return emptyList()
            val out = mutableListOf("--- BYD dashboard map and windshield HUD (read-only) ---")
            section(out, "Firmware") { firmware() }
            section(out, "Displays") { displays(context) }
            section(out, "Dashboard map") { dashboardMap(context) }
            section(out, "Windshield HUD and cluster guidance") { hud(context) }
            section(out, "Stock navigation receivers") { receivers(context) }
            out
        }.getOrElse { listOf("--- BYD dashboard map and windshield HUD ---", "  (unavailable: ${it.javaClass.simpleName})") }
    }

    private fun appliesHere(): Boolean = DiLink50.onThisUnit ||
        listOf(Build.MANUFACTURER, Build.BRAND, Build.FINGERPRINT).any { it?.contains("BYD", ignoreCase = true) == true }

    private fun section(out: MutableList<String>, title: String, block: () -> List<String>) {
        out += "[$title]"
        val lines = try {
            block().ifEmpty { listOf("(none)") }
        } catch (t: Throwable) {
            listOf("(unavailable: ${t.javaClass.simpleName}: ${t.message})")
        }
        out += lines.map { "  $it" }
    }

    private fun firmware(): List<String> {
        val lines = mutableListOf(
            "fingerprint=${Build.FINGERPRINT}",
            "brand=${Build.BRAND} manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} product=${Build.PRODUCT} device=${Build.DEVICE}",
            "board=${Build.BOARD} hardware=${Build.HARDWARE} Android=${Build.VERSION.RELEASE} API=${Build.VERSION.SDK_INT}",
        )
        if (Build.VERSION.SDK_INT >= 31) lines += "soc=${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
        lines += "DiLink 5.0 recognised=${DiLink50.onThisUnit}; measured DiLink 5.1 dashboard layout=${ClusterMapConfig.measured(Build.FINGERPRINT)}"
        return lines
    }

    // ---- Displays ----

    private fun displays(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < 17) return listOf("(not read below Android 4.2)")
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return listOf("(no display service)")
        val presentation = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).map { it.displayId }.toSet()
        return manager.displays.map { display ->
            val metrics = DisplayMetrics().also {
                @Suppress("DEPRECATION")
                display.getRealMetrics(it)
            }
            displayLine(
                id = display.displayId,
                name = display.name,
                type = hidden(display, "getType") as? Int,
                width = metrics.widthPixels,
                height = metrics.heightPixels,
                densityDpi = metrics.densityDpi,
                flags = display.flags,
                state = if (Build.VERSION.SDK_INT >= 20) display.state else null,
                presentation = display.displayId in presentation,
                valid = display.isValid,
                owner = hidden(display, "getOwnerPackageName") as? String,
                ownPackage = context.packageName,
            )
        } + ("presentation displays (the only ones the dashboard map may use): " +
            presentation.sorted().joinToString().ifEmpty { "none" })
    }

    /** Hidden Display getters; null where Android blocks them. */
    private fun hidden(display: Display, method: String): Any? =
        runCatching { Display::class.java.getMethod(method).invoke(display) }.getOrNull()

    /**
     * One display. Reports are shared publicly, so a name is printed for the built-in screen, BYD's
     * projection layers and other displays the firmware itself owns; a cast target is called what
     * its owner called it, and an app's own display is that app's business, so those are not named.
     */
    internal fun displayLine(
        id: Int, name: String?, type: Int?, width: Int, height: Int, densityDpi: Int, flags: Int,
        state: Int?, presentation: Boolean, valid: Boolean, owner: String?, ownPackage: String,
    ): String = buildString {
        val shownOwner = owner?.takeIf { it.isNotBlank() }?.let { if (systemOwner(it, ownPackage)) it else "(an app)" }
        append("$id: ${shownName(id, name, type, shownOwner)} ${width}x$height ${densityDpi}dpi")
        append(" flags=$flags").append(flagNames(flags).let { if (it.isEmpty()) "" else " (${it.joinToString(", ")})" })
        append(" type=${typeName(type)}")
        if (state != null) append(" state=${stateName(state)}")
        append(if (presentation) " presentation" else " not-presentation")
        if (!valid) append(" invalid")
        if (shownOwner != null) append(" owner=$shownOwner")
    }

    private val NAME_HINTS = Regex(
        "fission|xdja|projection|cluster|meter|instrument|hud|dashboard|built-?in|bosdisplay|byd|内置|内建",
        RegexOption.IGNORE_CASE,
    )

    private fun shownName(id: Int, name: String?, type: Int?, shownOwner: String?): String = when {
        name.isNullOrBlank() -> "(no name)"
        type == TYPE_WIFI -> "(wireless display)"
        id == 0 || NAME_HINTS.containsMatchIn(name) -> name
        type == TYPE_INTERNAL || type == TYPE_OVERLAY -> name
        shownOwner != null && shownOwner != "(an app)" -> name
        else -> "(other)"
    }

    private fun systemOwner(owner: String, ownPackage: String): Boolean =
        owner == ownPackage || owner == "android" ||
            listOf("com.android.", "com.byd.", "com.xdja.", "com.ts.", "com.qualcomm.", "com.qti.").any { owner.startsWith(it) }

    internal fun flagNames(flags: Int): List<String> {
        val names = listOf(
            1 to "protected buffers", 2 to "secure", 4 to "private", 8 to "presentation", 16 to "round",
            32 to "insecure keyguard", 64 to "system decorations", 128 to "trusted", 256 to "own display group",
            512 to "always unlocked", 1024 to "no touch feedback", 2048 to "own focus",
        )
        val known = names.fold(0) { all, (bit, _) -> all or bit }
        return names.filter { (bit, _) -> flags and bit != 0 }.map { it.second } +
            listOfNotNull((flags and known.inv()).takeIf { it != 0 }?.let { "other bits $it" })
    }

    internal fun typeName(type: Int?): String = when (type) {
        null -> "unreadable"
        0 -> "unknown"
        TYPE_INTERNAL -> "internal"
        2 -> "external"
        TYPE_WIFI -> "wifi"
        TYPE_OVERLAY -> "overlay"
        5 -> "virtual"
        else -> "type $type"
    }

    internal fun stateName(state: Int): String = when (state) {
        1 -> "off"
        2 -> "on"
        3 -> "doze"
        4 -> "doze-suspend"
        5 -> "vr"
        6 -> "on-suspend"
        else -> "unknown($state)"
    }

    private const val TYPE_INTERNAL = 1
    private const val TYPE_WIFI = 3
    private const val TYPE_OVERLAY = 4

    // ---- Dashboard map ----

    private fun dashboardMap(context: Context): List<String> {
        val settings = Settings(context)
        val lines = mutableListOf("setting on=${settings.clusterMapEnabled}")
        // The switch can be turned at any time; a connection goes by what it told the phone when it began.
        lines += "last connection: ${DashboardMap.Session.describe()}"
        // No phone in it: whether this dashboard shows BLYD's window at all, as the driver answered.
        lines += "test picture: ${settings.dashboardTestResult.ifEmpty { "not run" }}"
        if (Build.VERSION.SDK_INT >= 21) {
            val display = ClusterMapScreen.findDisplay(context)
            lines += "display the map would use now=${display?.let { "${it.displayId}:${it.name}" } ?: "none"}"
        }
        lines += "how it is picked: " + when {
            ClusterMapConfig.measured(Build.FINGERPRINT) -> "measured DiLink 5.1 build, the layer of the cluster theme"
            DiLink50.onThisUnit -> "DiLink 5.0, ${DiLink50.MAP_LAYER} first (the layer DiPlay verified on DiLink 5.0), " +
                "then the base layer, any other _0 layer, any projection layer; BLYD waits for one to appear"
            else -> "the base projection layer, then its _0 layer, then any projection layer; else the DiLink 3/4 layer by exact name and size"
        }
        lines += "map window inside the panel=" + if (ClusterMapConfig.measured(Build.FINGERPRINT)) "per cluster theme" else "the whole 1920x720 picture"
        lines += "display over other apps=${com.andrerinas.openheadunit.utils.AppPermissions.isOverlayGranted(context)}"
        if (Build.VERSION.SDK_INT >= 28) lines += "usage access (follows the cluster theme on DiLink 5.1)=${DiLink51ClusterMonitor.hasAccess(context)}"
        return lines
    }

    // ---- HUD ----

    private fun hud(context: Context): List<String> {
        val lines = mutableListOf(
            "navigation setting on=${Settings(context).bydNavigationEnabled}",
            "navigation setting shown=${BydNavigationOutputs.available(context)}",
            "guidance goes to ${BydNavigationOutputs.describe(context)}",
        )
        if (DiLink50.onThisUnit) {
            lines += "DiLink 5.0 ClusterDebug experiment offered=${BydStandaloneHudOutput.experimentOffered(context)} " +
                "opted in=${DiLink50.standaloneHudOptIn(context)}"
        }
        return lines
    }

    // ---- Receivers ----

    private fun receivers(context: Context): List<String> {
        val pm = context.packageManager
        val lines = mutableListOf<String>()
        lines += BydStandaloneHudOutput.receiverFacts(context)
        for (pkg in BydClusterOutput.PACKAGES) {
            val info = packageLine(pm, pkg)
            lines += info
            if (info.endsWith("not found")) continue
            val receivers = runCatching {
                @Suppress("DEPRECATION")
                pm.queryBroadcastReceivers(Intent("AUTONAVI_STANDARD_BROADCAST_SEND").setPackage(pkg), 0)
            }.getOrNull().orEmpty()
            lines += "  receivers of AUTONAVI_STANDARD_BROADCAST_SEND: " + receivers.joinToString { r ->
                val a = r.activityInfo
                "${a.name.removePrefix(pkg)} exported=${a.exported} enabled=${a.enabled} permission=${a.permission ?: "none"}"
            }.ifEmpty { "none" }
        }
        val someip = packageLine(pm, BydHudBridge.SOMEIP_PACKAGE)
        lines += someip
        if (!someip.endsWith("not found")) {
            lines += runCatching {
                val service = pm.getServiceInfo(ComponentName(BydHudBridge.SOMEIP_PACKAGE, BydHudBridge.SOMEIP_CLASS), 0)
                "  service ${service.name.removePrefix(BydHudBridge.SOMEIP_PACKAGE)}: enabled=${service.enabled} " +
                    "exported=${service.exported} permission=${service.permission ?: "none"}"
            }.getOrElse { "  service ${BydHudBridge.SOMEIP_CLASS}: not found (${it.javaClass.simpleName})" }
        }
        lines += "Other BYD packages (containerservice, automap, launchermap) are hidden from apps on Android 11+ " +
            "unless the manifest lists them under <queries>, so they are not looked up here."
        return lines
    }

    private fun packageLine(pm: PackageManager, pkg: String): String {
        val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: return "$pkg: not found"
        val system = (info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
        val enabled = info.applicationInfo?.enabled ?: false
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return "$pkg: ${info.versionName ?: "?"} ($code) system=$system enabled=$enabled"
    }
}
