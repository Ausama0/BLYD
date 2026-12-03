package com.andrerinas.openheadunit.utils.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import java.io.File

/** Hands a verified APK to Android's installer through a PackageInstaller session. */
internal object UpdateInstaller {
    const val ACTION_INSTALL_STATUS = "com.andrerinas.openheadunit.update.INSTALL_STATUS"

    /**
     * From Android 8.0 the driver must allow BLYD to install apps ("Install unknown apps") before
     * it can update itself. Below that, the session's own confirmation is enough.
     */
    fun needsInstallPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()

    /** The "Install unknown apps" screen for this app, or null before Android 8.0. */
    fun installPermissionIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 26) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
        } else {
            null
        }

    /**
     * Writes [apk] into a new session and commits it. Android then answers [UpdateInstallReceiver]:
     * first with STATUS_PENDING_USER_ACTION (its confirmation screen), then with the result.
     * Throws when the session cannot be written or committed; the session is then abandoned.
     */
    @RequiresApi(21)
    fun commit(context: Context, apk: File): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(apk.length())
        val sessionId = installer.createSession(params)
        try {
            val session = installer.openSession(sessionId)
            try {
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
                    session.fsync(out)
                }
                session.commit(statusIntent(context, sessionId).intentSender)
            } finally {
                session.close()
            }
        } catch (e: Exception) {
            try {
                installer.abandonSession(sessionId)
            } catch (ignored: RuntimeException) {
                // Already committed or gone; nothing left to clean up.
            }
            throw e
        }
        return sessionId
    }

    private fun statusIntent(context: Context, sessionId: Int): PendingIntent {
        val intent = Intent(context, UpdateInstallReceiver::class.java)
            .setAction(ACTION_INSTALL_STATUS)
            .setPackage(context.packageName)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        // The installer fills in the status extras, so the intent has to be mutable (it is explicit).
        if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(context, sessionId, intent, flags)
    }
}
