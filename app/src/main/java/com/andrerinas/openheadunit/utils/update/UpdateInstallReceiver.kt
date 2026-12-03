package com.andrerinas.openheadunit.utils.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat

/**
 * Answers from Android's installer about a session [UpdateInstaller] committed. Not exported: only
 * the PendingIntent BLYD gave the installer reaches it.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateInstaller.ACTION_INSTALL_STATUS) return
        if (Build.VERSION.SDK_INT < 21) return
        val app = context.applicationContext
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            UpdateChecker.onInstallResult(app, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            return
        }
        // Android wants the driver to confirm: show its confirmation screen.
        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        if (confirm == null) {
            UpdateChecker.onInstallResult(app, PackageInstaller.STATUS_FAILURE, "no confirmation screen")
            return
        }
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(confirm)
            UpdateChecker.onConfirmationShown()
        } catch (e: RuntimeException) {
            UpdateLog.w("could not open Android's install confirmation: ${UpdateLog.describe(e)}")
            UpdateChecker.onInstallResult(app, PackageInstaller.STATUS_FAILURE, "confirmation screen did not open")
        }
    }
}
