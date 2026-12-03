package com.andrerinas.openheadunit.hud

import android.content.Context
import android.os.Build

/**
 * BYD DiLink 5.0 head units (Android 12, Qualcomm SM7325: Sealion 06, Seal 06, Song L, Qin L, Tang
 * 2024 …), recognised by the firmware's name rather than by one exact build, so an OTA does not drop
 * a car off the list. The fingerprint has the form
 * `BYD-AUTO/DiLink5.0/DiLink5.0:12/SKQ1.230128.001/eng.build.<date>:user/release-keys`.
 *
 * What is known about these units, all from DiPlay (the CarPlay receiver by the same author):
 *
 * - Dashboard map, verified: DiPlay drew the CarPlay cluster map on `shared_fission_bg_XDJAScreenProjection_0`
 *   on build `eng.build.20251111.182747`; the base `fission_bg_XDJAScreenProjection` layer is hidden from
 *   apps there. A Sealion-class report (DiPlay #1069, build `eng.build.20251231.210638`) lists only the
 *   shared `_0` and `_1` layers, both 1920x720 with only FLAG_PRESENTATION, as displays 3 and 4: the
 *   firmware creates them at run time. The car shows the layer in Small or Full screen navi.
 * - Windshield HUD, reported: the SOME/IP HUD service and the AMap cluster broadcast showed arrows on
 *   DiLink 5.0 (DiPlay's contributor; a Song L DM-i in DiPlay #636; a Sealion 06 until its "7.0 UI"
 *   update, DiPlay #1090, where the HUD then stayed empty for reasons not yet known).
 * - Windshield HUD, unverified: the ClusterDebug receiver that drives the HUD on the measured DiLink 5.1
 *   build is installed on DiLink 5.0 with the same version and signing certificate (#1069, #1090), but no
 *   DiLink 5.0 car has yet shown arrows through it. BLYD offers it there only as an opt-in experiment.
 *
 * Everything here except [onThisUnit] and the opt-in store is pure, so the detection is unit-tested.
 */
internal object DiLink50 {

    /** BRAND/PRODUCT/DEVICE:RELEASE/… with a BYD brand; the product and device are checked separately. */
    private val FINGERPRINT = Regex("^\\s*(BYD[^/]*)/([^/]*)/([^/:]*):", RegexOption.IGNORE_CASE)

    /** "DiLink5.0" or "DiLink 5.0", not 5.01 or 5.1. */
    private val NAME = Regex("^DiLink ?5\\.0(?![0-9])", RegexOption.IGNORE_CASE)

    /** Whether [fingerprint] is a BYD DiLink 5.0 build. */
    fun matches(fingerprint: String?): Boolean {
        val match = FINGERPRINT.find(fingerprint ?: return false) ?: return false
        return isDiLink50Name(match.groupValues[2]) || isDiLink50Name(match.groupValues[3])
    }

    /**
     * The same test on the separate build fields as well, for firmware whose fingerprint is not in the
     * usual form: a BYD brand or maker and a DiLink 5.0 product or device.
     */
    fun matches(fingerprint: String?, brand: String?, manufacturer: String?, product: String?, device: String?): Boolean =
        matches(fingerprint) ||
            ((isByd(brand) || isByd(manufacturer)) && (isDiLink50Name(product) || isDiLink50Name(device)))

    private fun isByd(value: String?) = value != null && value.trim().startsWith("BYD", ignoreCase = true)

    private fun isDiLink50Name(value: String?) = value != null && NAME.containsMatchIn(value.trim())

    /** Whether this head unit runs DiLink 5.0. Read once: the build fields do not change while running. */
    val onThisUnit: Boolean by lazy {
        runCatching { matches(Build.FINGERPRINT, Build.BRAND, Build.MANUFACTURER, Build.PRODUCT, Build.DEVICE) }
            .getOrDefault(false)
    }

    // ---- Dashboard map ----

    const val BASE_LAYER = "fission_bg_XDJAScreenProjection"

    /** The layer DiPlay drew its cluster map on, on DiLink 5.0. */
    const val MAP_LAYER = "shared_${BASE_LAYER}_0"

    /**
     * The dashboard display among the presentation displays [names] on DiLink 5.0: the verified shared
     * layer first, then the order every other DiLink 5 unit uses (the base layer, any other `_0`, any
     * projection layer). Null when none of them is there yet.
     */
    fun clusterLayer(names: List<String?>): String? {
        val present = names.filterNotNull()
        return present.firstOrNull { it == MAP_LAYER }
            ?: present.firstOrNull { it == BASE_LAYER }
            ?: present.firstOrNull { it.contains(BASE_LAYER) && it.endsWith("_0") }
            ?: present.firstOrNull { it.contains(BASE_LAYER) }
    }

    // ---- Windshield HUD ----

    /** Which way the ClusterDebug receiver ("standalone" windshield HUD) is used, if at all. */
    enum class StandaloneRoute {
        /** The exact DiLink 5.1 build it was confirmed on; always used there, as before. */
        VALIDATED_DILINK51,

        /** A DiLink 5.0 unit whose driver opted in to the experiment. */
        DILINK50_EXPERIMENT,
    }

    /**
     * The standalone route for a unit, before the receiver itself is checked: the validated build always,
     * DiLink 5.0 only when the driver opted in, anything else never.
     */
    fun standaloneRoute(validatedBuild: Boolean, dilink50: Boolean, optedIn: Boolean): StandaloneRoute? = when {
        validatedBuild -> StandaloneRoute.VALIDATED_DILINK51
        dilink50 && optedIn -> StandaloneRoute.DILINK50_EXPERIMENT
        else -> null
    }

    /**
     * Kept in the app's settings file. Settings export and "Reset settings" only cover the keys listed
     * in utils/SettingsBackupManager.backupKeys, so until this key is added there they leave it alone.
     */
    private const val KEY_STANDALONE_HUD = "byd-dilink50-standalone-hud"

    /** The driver's opt-in to the DiLink 5.0 ClusterDebug experiment; off until turned on in Settings. */
    fun standaloneHudOptIn(context: Context): Boolean = runCatching {
        context.getSharedPreferences(com.andrerinas.openheadunit.utils.Settings.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_STANDALONE_HUD, false)
    }.getOrDefault(false)

    fun setStandaloneHudOptIn(context: Context, enabled: Boolean) {
        context.getSharedPreferences(com.andrerinas.openheadunit.utils.Settings.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_STANDALONE_HUD, enabled).apply()
    }
}
