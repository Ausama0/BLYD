package com.andrerinas.openheadunit.hud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresApi
import com.andrerinas.openheadunit.utils.AppLog
import java.security.MessageDigest

/** Ordinary-app IPC to the real stock receiver. No shell, local socket or permission grant. */
internal class BydStandaloneHudOutput private constructor(context: Context, private val route: DiLink50.StandaloneRoute) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("byd_standalone_hud", Context.MODE_PRIVATE)
    private val session = BydStandaloneSession(
        send = { packet ->
            app.sendBroadcast(Intent("byd.hud.NAVIGATION").setComponent(TARGET)
                .putExtra("normal", packet).addFlags(Intent.FLAG_RECEIVER_FOREGROUND))
            Log.d(TAG, "dispatch uid=${Process.myUid()} bytes=${packet.split(',').size}")
        },
        rememberPendingClear = { pending ->
            check(prefs.edit().putBoolean("pending_clear", pending).commit()) { "Cannot persist HUD cleanup" }
        },
        needsRecovery = prefs.getBoolean("pending_clear", false),
    )

    /** Last state written to the app log on the DiLink 5.0 experiment, so each change is logged once. */
    private var experimentState: String? = null

    init {
        Log.i(TAG, "Standalone navigation ready uid=${Process.myUid()} helper=none route=$route")
        // Retain the journal if dispatch fails; the next scheduled tick retries.
        runCatching { session.clear() }.onFailure { Log.w(TAG, "Startup clear will retry", it) }
    }

    fun update(icon: Int, exit: Int, distanceMeters: Int, road: String) {
        session.update(icon, exit, distanceMeters, road)
        if (route == DiLink50.StandaloneRoute.DILINK50_EXPERIMENT) {
            val drawn = BydFactoryTurnCode.map(icon, exit) != null && distanceMeters in 0..BydStandalonePackets.MAX_DISTANCE_METERS
            noteExperiment(
                if (drawn) "sending the arrow, distance and street to ${TARGET.packageName} once a second. " +
                    "Android does not report whether the HUD draws them; check the windshield."
                else "this maneuver has no ClusterDebug arrow (icon $icon), so nothing is shown for it",
            )
        }
    }

    fun clear() {
        session.clear()
        if (route == DiLink50.StandaloneRoute.DILINK50_EXPERIMENT && experimentState != null) noteExperiment("guidance cleared")
    }

    private fun noteExperiment(state: String) {
        if (state == experimentState) return
        experimentState = state
        AppLog.i("BYD navigation (DiLink 5.0 HUD experiment): $state")
    }

    companion object {
        private const val TAG = "BYD-Standalone-Live"
        internal const val RECEIVER_PACKAGE = "com.byd.clusterdebug"
        internal const val RECEIVER_CLASS = "com.byd.clusterdebug.BroadcastReceiverCAN"
        private val TARGET = ComponentName(RECEIVER_PACKAGE, RECEIVER_CLASS)

        /** The DiLink 5.1 build the route was confirmed on. */
        private const val VALIDATED_FINGERPRINT = "BYD-AUTO/IVI/IVI:13/TP1A.220624.014/eng.build20260722.221155:user/release-keys"

        /** The receiver confirmed on that build: its version and its only signing certificate (SHA-256). */
        internal const val VERIFIED_VERSION = 10601004L
        internal const val VERIFIED_SIGNER = "efe3ca8ada0d10c655c3df9910ad2ebc121a47d9a6358434eb24074309933efc"

        private val PACKAGES = setOf(
            "com.andrerinas.headunitrevived", "com.blyd.auto", "com.shihab.diplay",
            "com.andrerinas.headunitrevived.bydhudtest", "com.blyd.auto.test", "com.shihab.diplay.hudtest")

        @Volatile var syntheticHold = false

        fun create(context: Context): BydStandaloneHudOutput? =
            route(context)?.let { BydStandaloneHudOutput(context, it) }

        /** Enable production and diagnostic packages only on the physically tested firmware, or the opted-in DiLink 5.0 experiment. */
        fun available(context: Context): Boolean = route(context) != null

        /**
         * The route in use on this unit: the validated DiLink 5.1 build exactly as before, or DiLink 5.0
         * while its driver has opted in; in both cases only with the verified stock receiver.
         */
        fun route(context: Context): DiLink50.StandaloneRoute? {
            if (Build.VERSION.SDK_INT < 28 || context.packageName !in PACKAGES) return null
            val validated = Build.FINGERPRINT == VALIDATED_FINGERPRINT
            val route = DiLink50.standaloneRoute(
                validatedBuild = validated,
                dilink50 = !validated && DiLink50.onThisUnit,
                optedIn = !validated && DiLink50.onThisUnit && DiLink50.standaloneHudOptIn(context),
            ) ?: return null
            return route.takeIf { receiverVerified(context) }
        }

        /**
         * Whether Settings may offer the DiLink 5.0 experiment: a DiLink 5.0 unit whose ClusterDebug receiver
         * is the very one confirmed on DiLink 5.1 (same version, system app, open receiver, same certificate).
         */
        fun experimentOffered(context: Context): Boolean =
            Build.VERSION.SDK_INT >= 28 && context.packageName in PACKAGES &&
                Build.FINGERPRINT != VALIDATED_FINGERPRINT && DiLink50.onThisUnit && receiverVerified(context)

        /**
         * After a force-stop the last DiLink 5.0 experiment arrow can stay on the windshield, and with the
         * experiment since turned off nothing else would clear it. Sends the journaled clear once, off the
         * main thread. With the experiment on, the output's first tick recovers it through [create], as on
         * the validated build, so this leaves both of those alone.
         */
        fun recoverIfNeeded(context: Context) {
            if (Build.VERSION.SDK_INT < 28 || !DiLink50.onThisUnit || DiLink50.standaloneHudOptIn(context)) return
            val app = context.applicationContext
            if (!app.getSharedPreferences("byd_standalone_hud", Context.MODE_PRIVATE).getBoolean("pending_clear", false)) return
            Thread({
                runCatching {
                    if (experimentOffered(app)) {
                        BydStandaloneHudOutput(app, DiLink50.StandaloneRoute.DILINK50_EXPERIMENT)
                        AppLog.i("BYD navigation (DiLink 5.0 HUD experiment): cleared an arrow left by an interrupted session")
                    }
                }.onFailure { Log.w(TAG, "Recovery clear failed", it) }
            }, "blyd-standalone-recovery").apply { isDaemon = true }.start()
        }

        /** The receiver's facts for the diagnostic report; never throws. */
        internal fun receiverFacts(context: Context): List<String> {
            if (Build.VERSION.SDK_INT < 28) return listOf("$RECEIVER_PACKAGE: not checked below Android 9")
            return runCatching {
                val manager = context.packageManager
                val info = manager.getPackageInfo(RECEIVER_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
                val receiver = runCatching { manager.getReceiverInfo(TARGET, 0) }.getOrNull()
                val signers = info.signingInfo?.apkContentsSigners.orEmpty().map { sha256(it.toByteArray()) }
                val system = (info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
                listOf(
                    "$RECEIVER_PACKAGE: ${info.versionName ?: "?"} (${info.longVersionCode}) system=$system " +
                        "verified version=${info.longVersionCode == VERIFIED_VERSION}",
                    if (receiver == null) "receiver $RECEIVER_CLASS: not found"
                    else "receiver $RECEIVER_CLASS: enabled=${receiver.enabled} exported=${receiver.exported} " +
                        "permission=${receiver.permission ?: "none"}",
                    "signing certificates=${signers.size}; the one verified on DiLink 5.1=${signers == listOf(VERIFIED_SIGNER)}" +
                        if (signers.isNotEmpty() && signers != listOf(VERIFIED_SIGNER)) " (sha256 ${signers.joinToString()})" else "",
                    "matches the receiver verified on DiLink 5.1=${receiverVerified(context)}",
                )
            }.getOrElse {
                if (it is PackageManager.NameNotFoundException) listOf("$RECEIVER_PACKAGE: not found")
                else listOf("$RECEIVER_PACKAGE: unreadable (${it.javaClass.simpleName}: ${it.message})")
            }
        }

        @RequiresApi(28)
        private fun receiverVerified(context: Context): Boolean {
            return runCatching {
                val manager = context.packageManager
                val info = manager.getPackageInfo(TARGET.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val receiver = manager.getReceiverInfo(TARGET, 0)
                val signers = info.signingInfo?.apkContentsSigners ?: return false
                info.longVersionCode == VERIFIED_VERSION &&
                    info.applicationInfo!!.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                    receiver.enabled && receiver.exported && receiver.permission.isNullOrEmpty() &&
                    signers.size == 1 && sha256(signers[0].toByteArray()) == VERIFIED_SIGNER
            }.getOrDefault(false)
        }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
