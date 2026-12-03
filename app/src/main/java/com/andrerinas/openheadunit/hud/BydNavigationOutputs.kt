package com.andrerinas.openheadunit.hud

import android.content.Context
import android.os.Build
import android.util.Log
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object BydNavigationOutputs {
    /** Recover a journaled interrupted output when the app opens, even before a phone reconnects. */
    fun onAppOpened(context: Context) {
        // DiLink 5.0 only: clears an experiment arrow left by a force-stop even if the experiment is now off.
        BydStandaloneHudOutput.recoverIfNeeded(context)
        if (BydStandaloneHudOutput.available(context)) start(context)
    }
    fun setDiagnosticHold(hold: Boolean) { BydStandaloneHudOutput.syntheticHold = hold }
    private val latest = LatestNavigationOutput()
    @Volatile private var active = false
    // While a debug synthetic sequence runs, the scheduled outputs must not overwrite it.
    @Volatile internal var syntheticHold = false
    private var initialized = false
    private const val SOMEIP_PACKAGE = "com.ts.car.someip.service"

    fun available(context: Context): Boolean = Build.VERSION.SDK_INT >= 28 &&
        (BydStandaloneHudOutput.available(context) || clusterPackage(context) != null || installed(context, SOMEIP_PACKAGE) ||
            BydStandaloneHudOutput.experimentOffered(context))

    private fun clusterPackage(context: Context): String? = BydClusterOutput.PACKAGES.firstOrNull { installed(context, it) }

    private fun installed(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /**
     * Which of this car's outputs guidance is sent to, in the order [start] picks them. Written
     * into the diagnostic report: two reports of a HUD that showed nothing (#58, #64) could only
     * be read by working this out from the package list and the source.
     */
    internal fun describe(context: Context): String = when {
        Build.VERSION.SDK_INT < 28 -> "none (needs Android 9 or newer)"
        else -> when (BydStandaloneHudOutput.route(context)) {
            DiLink50.StandaloneRoute.VALIDATED_DILINK51 -> "the standalone windshield HUD only"
            DiLink50.StandaloneRoute.DILINK50_EXPERIMENT ->
                "the standalone windshield HUD only (DiLink 5.0 experiment, opted in; the SOME/IP HUD and cluster broadcast are paused)"
            null -> listOfNotNull(
                clusterPackage(context)?.let { "the cluster broadcast to $it" },
                "the SOME/IP HUD".takeIf { installed(context, SOMEIP_PACKAGE) },
            ).ifEmpty { listOf("none") }.joinToString(" and ")
        }
    }

    @Synchronized fun start(context: Context) {
        Log.i("DiAuto-BYD", "start enabled=${Settings(context).bydNavigationEnabled} cluster=${clusterPackage(context)} hud=${installed(context, SOMEIP_PACKAGE)}")
        active = true
        if (initialized || !available(context)) return
        initialized = true
        val app = context.applicationContext
        if (BydStandaloneHudOutput.route(app) == DiLink50.StandaloneRoute.VALIDATED_DILINK51) {
            var standalone: BydStandaloneHudOutput? = null
            schedule("diauto-standalone-navi", app, repeatNs = 1_000_000_000L) { value ->
                val output = standalone ?: BydStandaloneHudOutput.create(app)?.also { standalone = it }
                if (value == null) output?.clear()
                else output?.update(value.clusterIcon, value.roundaboutExit, value.distanceMeters, value.road)
            }
            return // This firmware has one validated windshield transport.
        }
        if (DiLink50.onThisUnit && BydStandaloneHudOutput.experimentOffered(app)) {
            startDiLink50(app)
            return
        }
        if (DiLink50.onThisUnit) {
            AppLog.i("BYD navigation (DiLink 5.0): guidance goes to ${describe(app)}. The ClusterDebug HUD experiment is " +
                "not offered: its receiver is missing or is not the one verified on DiLink 5.1 (see the dashboard section of a report).")
        }
        startFactoryOutputs(app)
    }

    /** The cluster broadcast and the SOME/IP HUD, each while [gate] allows; every unit without the standalone route. */
    private fun startFactoryOutputs(app: Context, gate: () -> Boolean = { true }) {
        clusterPackage(app)?.let { target ->
            val cluster = BydClusterOutput(app, target)
            schedule("diauto-cluster", app, gate = gate, send = cluster::update)
        }
        if (installed(app, SOMEIP_PACKAGE)) {
            var hudInitialized = false
            schedule("diauto-hud", app, gate = gate) { value ->
                if (value != null && !hudInitialized) {
                    BydHudBridge.initialize(app)
                    hudInitialized = true
                }
                if (hudInitialized) BydHudBridge.update(value)
            }
        }
    }

    private val dilink50Route = AtomicReference<Boolean?>(null)

    /**
     * DiLink 5.0 with the verified ClusterDebug receiver: the factory outputs as on other firmware, and
     * while the driver has opted in, the DiLink 5.1 standalone route in their place (never both, as on
     * DiLink 5.1, so the two cannot fight over the HUD). The opt-in is read on every tick, so switching
     * it in Settings takes effect within seconds; the route left behind clears what it showed.
     */
    private fun startDiLink50(app: Context) {
        val experiment = {
            DiLink50.standaloneHudOptIn(app).also { on ->
                if (dilink50Route.getAndSet(on) != on) {
                    AppLog.i(
                        if (on) "BYD navigation (DiLink 5.0): HUD route = ClusterDebug receiver (experiment opted in in Settings; " +
                            "unconfirmed on DiLink 5.0). The SOME/IP HUD and the cluster broadcast are paused."
                        else "BYD navigation (DiLink 5.0): HUD route = ${factoryOutputs(app)}. " +
                            "The ClusterDebug experiment is available in Settings but off."
                    )
                }
            }
        }
        experiment() // Logs the route at once, before the first guidance.
        var standalone: BydStandaloneHudOutput? = null
        schedule("blyd-dilink50-standalone", app, repeatNs = 1_000_000_000L, gate = experiment) { value ->
            // Created on the first tick while opted in, as on DiLink 5.1, so its start-up clear recovers a
            // force-stopped session; never while opted out, so the receiver is not looked up every second.
            val output = standalone ?: if (value != null || DiLink50.standaloneHudOptIn(app)) {
                BydStandaloneHudOutput.create(app)?.also { standalone = it }
            } else null
            if (value == null) output?.clear()
            else output?.update(value.clusterIcon, value.roundaboutExit, value.distanceMeters, value.road)
        }
        startFactoryOutputs(app, gate = { !DiLink50.standaloneHudOptIn(app) })
    }

    private fun factoryOutputs(context: Context): String = listOfNotNull(
        clusterPackage(context)?.let { "the cluster broadcast to $it" },
        "the SOME/IP HUD service".takeIf { installed(context, SOMEIP_PACKAGE) },
    ).ifEmpty { listOf("nothing (neither service is installed)") }.joinToString(" and ")

    @Synchronized internal fun currentForDiagnostic(context: Context): BydGuidance? =
        if (context.packageName.endsWith(".bydhudtest") && active && Settings(context).bydNavigationEnabled) latest.current() else null

    @Synchronized internal fun update(value: BydGuidance?) { if (active) latest.update(value) }
    @Synchronized fun stop() { active = false; latest.update(null) }

    /**
     * Sends the latest guidance to [send] every 500 ms tick when it changed, and at least every
     * [repeatNs]. Null (nothing to show) while the session is inactive, the setting is off or [gate]
     * says this output is not the one in use.
     */
    private fun schedule(
        name: String,
        context: Context,
        repeatNs: Long = 5_000_000_000L,
        gate: () -> Boolean = { true },
        send: (BydGuidance?) -> Unit,
    ) {
        var previous: BydGuidance? = null
        var lastSendNs = 0L
        var lastFailure: String? = null
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, name).apply { isDaemon = true } }
            .scheduleWithFixedDelay({
                try {
                    if (syntheticHold || BydStandaloneHudOutput.syntheticHold) return@scheduleWithFixedDelay
                    val value = if (active && Settings(context).bydNavigationEnabled && gate()) latest.current() else null
                    val now = System.nanoTime()
                    if (value != previous || now - lastSendNs >= repeatNs) {
                        send(value)
                        previous = value
                        lastSendNs = now
                        lastFailure = null
                    }
                } catch (error: Exception) {
                    Log.w("DiAuto-BYD", "$name output failed", error)
                    // Into the app log too, which is what a diagnostic report carries; once per
                    // failure rather than on every tick, which runs twice a second.
                    val failure = "${error.javaClass.simpleName}: ${error.message}"
                    if (failure != lastFailure) {
                        lastFailure = failure
                        AppLog.w("BYD navigation: sending guidance through $name failed ($failure). Repeats of the same failure are not logged.")
                    }
                }
            }, 0, 500, TimeUnit.MILLISECONDS)
    }
}
