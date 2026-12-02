package com.andrerinas.openheadunit.utils.report

import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows a QR code of a prefilled GitHub "new issue" link, for a phone to open. Works with no
 * internet in the car at all. After an upload, [gistUrl] puts the full report's link first.
 */
object ReportQrDialog {
    fun show(fragment: Fragment, report: String? = null, gistUrl: String? = null) {
        val context = fragment.requireContext()
        val appContext = context.applicationContext
        val owner = fragment.viewLifecycleOwner
        val view = ReportDialogView(context)
        view.show(context.getString(R.string.report_upload_preparing), busy = true)
        val dialog = MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(R.string.report_qr_title)
            .setView(view.root)
            .setNegativeButton(R.string.close, null)
            .create()
        var job: Job? = null
        ReportSources.bind(owner, dialog) { job?.cancel() }
        dialog.show()
        job = owner.lifecycleScope.launch {
            // Without logs the summary still says what unit, what version and where wireless stopped.
            val text = report ?: withContext(Dispatchers.IO) { ReportSources.buildReport(appContext) }.orEmpty()
            val link = ReportSources.issueLink(context, text, gistUrl)
            AppLog.i("GitHubReport: issue link for a QR code built (%d characters)", link.length)
            val bitmap = withContext(Dispatchers.Default) { ReportSources.qr(link, view.qrPixels(large = true)) }
            if (bitmap == null) {
                view.show(context.getString(R.string.report_qr_failed))
            } else {
                view.show(
                    message = context.getString(R.string.report_qr_message),
                    qr = bitmap,
                    largeQr = true,
                    hint = context.getString(R.string.support_github_account_warning),
                )
            }
        }
    }
}
