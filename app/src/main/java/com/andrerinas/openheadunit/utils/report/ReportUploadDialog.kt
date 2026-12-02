package com.andrerinas.openheadunit.utils.report

import android.content.DialogInterface
import android.os.Build
import android.view.View
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.Failure
import com.andrerinas.openheadunit.utils.report.ReportSender.Outcome
import com.andrerinas.openheadunit.utils.report.ReportSender.Step
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * "Send to GitHub": one dialog that moves through checking the internet, signing in on the phone
 * (first time only), uploading, and the result. Closing it stops whatever it was doing.
 */
class ReportUploadDialog private constructor(private val fragment: Fragment, private val onClosed: () -> Unit) {
    private val context = fragment.requireContext()
    private val appContext = context.applicationContext
    private val owner = fragment.viewLifecycleOwner
    private val view = ReportDialogView(context)
    // Buttons get their labels and actions per state; a blank label only makes them exist.
    private val dialog: AlertDialog = MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
        .setTitle(R.string.report_upload_title)
        .setView(view.root)
        .setPositiveButton(" ", null)
        .setNeutralButton(" ", null)
        .setNegativeButton(" ", null)
        .create()
    private var job: Job? = null
    /** Built once and reused by Retry, so a retry sends what the driver chose to send. */
    private var report: String? = null
    private var internet = InternetCheck.State.UNCONFIRMED

    private class Action(@StringRes val label: Int, val run: () -> Unit)

    private val cancel get() = Action(R.string.cancel) { dialog.dismiss() }
    private val close get() = Action(R.string.close) { dialog.dismiss() }
    private val retry get() = Action(R.string.report_upload_retry) { start() }
    private val showQr get() = Action(R.string.show_report_qr) { ReportQrDialog.show(fragment, report, null) }

    private fun open() {
        dialog.setCanceledOnTouchOutside(false)
        ReportSources.bind(owner, dialog) {
            job?.cancel()
            onClosed()
        }
        dialog.show()
        start()
    }

    private fun start() {
        job?.cancel()
        job = owner.lifecycleScope.launch {
            val clientId = context.getString(R.string.github_oauth_client_id).trim()
            if (clientId.isEmpty()) {
                AppLog.i("GitHubReport: sending is not set up in this build (no OAuth client ID)")
                state(R.string.report_upload_title, context.getString(R.string.report_upload_not_set_up))
                buttons(positive = showQr, negative = close)
                return@launch
            }
            busy(R.string.report_upload_checking_internet)
            internet = withContext(Dispatchers.IO) { InternetCheck.state(appContext) }
            if (internet == InternetCheck.State.NONE) {
                AppLog.i("GitHubReport: the car has no internet connection")
                failed(context.getString(R.string.report_upload_no_internet))
                return@launch
            }
            busy(R.string.report_upload_preparing)
            val text = report ?: withContext(Dispatchers.IO) { ReportSources.buildReport(appContext) }
            if (text == null) {
                failed(context.getString(R.string.report_upload_report_failed))
                return@launch
            }
            report = text
            val sender = ReportSender(UrlConnectionReportHttp(), GitHubReportAuthStore(appContext), clientId, ReportSources.userAgent())
            val outcome = try {
                sender.send(text, Date(), Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty(), ::onStep)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // Old HTTP stacks throw more than IOException; none of it may take the app down.
                AppLog.e("GitHubReport: sending stopped", e)
                Outcome.UploadFailed(e.javaClass.simpleName)
            }
            finish(outcome)
        }
    }

    private fun onStep(step: Step) = when (step) {
        Step.RequestingCode -> busy(R.string.report_upload_contacting_github)
        is Step.EnterCode -> enterCode(step)
        Step.Uploading -> busy(R.string.report_upload_uploading)
    }

    private fun enterCode(step: Step.EnterCode) {
        val address = step.verificationUri.removePrefix("https://")
        state(
            R.string.report_upload_sign_in_title,
            context.getString(R.string.report_upload_enter_code),
            code = step.userCode,
            qr = ReportSources.qr(step.verificationUri, view.qrPixels(large = false)),
            hint = context.getString(R.string.report_upload_or_open, address) + "\n" +
                context.getString(R.string.report_upload_waiting),
            busy = true,
        )
        buttons(negative = cancel)
    }

    private fun finish(outcome: Outcome) = when (outcome) {
        is Outcome.Sent -> sent(outcome.htmlUrl)
        is Outcome.SignInFailed -> when (outcome.failure) {
            Failure.EXPIRED -> failed(context.getString(R.string.report_upload_code_expired))
            Failure.DENIED -> failed(context.getString(R.string.report_upload_denied))
            Failure.NOT_SET_UP -> failed(context.getString(R.string.report_upload_setup_problem, outcome.detail), canRetry = false)
            Failure.UNEXPECTED -> failed(context.getString(R.string.report_upload_unexpected, outcome.detail))
        }
        Outcome.SignInRefused -> failed(context.getString(R.string.report_upload_sign_in_refused))
        Outcome.RateLimited -> failed(context.getString(R.string.report_upload_rate_limited))
        is Outcome.UploadFailed -> failed(context.getString(R.string.report_upload_refused, outcome.detail))
        // Android not having confirmed the internet, and GitHub not answering, mean the same thing.
        is Outcome.Unreachable -> failed(context.getString(
            if (internet == InternetCheck.State.CONFIRMED) R.string.report_upload_unreachable else R.string.report_upload_no_internet))
    }

    private fun sent(url: String) {
        state(
            R.string.report_upload_sent_title,
            context.getString(R.string.report_upload_sent_message),
            qr = ReportSources.qr(url, view.qrPixels(large = false)),
            hint = url,
        )
        buttons(
            positive = Action(R.string.report_upload_open_issue) { ReportQrDialog.show(fragment, report, url) },
            negative = Action(R.string.diagnostic_done) { dialog.dismiss() },
        )
    }

    private fun busy(@StringRes message: Int) {
        state(R.string.report_upload_title, context.getString(message), busy = true)
        buttons(negative = cancel)
    }

    private fun failed(message: String, canRetry: Boolean = true) {
        state(R.string.report_upload_failed_title, message)
        if (canRetry) buttons(positive = retry, neutral = showQr, negative = close)
        else buttons(positive = showQr, negative = close)
    }

    private fun state(
        @StringRes title: Int,
        message: String,
        code: String? = null,
        qr: android.graphics.Bitmap? = null,
        hint: String? = null,
        busy: Boolean = false,
    ) {
        dialog.setTitle(title)
        view.show(message, code = code, qr = qr, hint = hint, busy = busy)
    }

    private fun buttons(positive: Action? = null, neutral: Action? = null, negative: Action? = null) {
        button(DialogInterface.BUTTON_POSITIVE, positive)
        button(DialogInterface.BUTTON_NEUTRAL, neutral)
        button(DialogInterface.BUTTON_NEGATIVE, negative)
    }

    private fun button(which: Int, action: Action?) {
        val button = dialog.getButton(which) ?: return
        if (action == null) {
            button.visibility = View.GONE
            return
        }
        button.visibility = View.VISIBLE
        button.text = context.getString(action.label)
        // Set on the button itself so a press does not also close the dialog.
        button.setOnClickListener { action.run() }
    }

    companion object {
        /** [onClosed] runs when the dialog goes, whichever way; a sign-in may have been stored. */
        fun show(fragment: Fragment, onClosed: () -> Unit = {}) {
            ReportUploadDialog(fragment, onClosed).open()
        }
    }
}
