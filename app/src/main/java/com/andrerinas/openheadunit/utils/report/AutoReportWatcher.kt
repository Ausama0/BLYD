package com.andrerinas.openheadunit.utils.report

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.LocaleHelper
import com.andrerinas.openheadunit.utils.WirelessStatus
import com.andrerinas.openheadunit.utils.report.GitHubGist.UploadResult
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/**
 * Opt-in automatic reports: when wireless fails, the diagnostic report goes to GitHub as a secret
 * gist with the sign-in "Send to GitHub" already stored, without anyone pressing anything.
 *
 * It never starts a sign-in and never forgets one: with no sign-in stored, or one GitHub refuses,
 * it only logs and stops. Started once from App.onCreate; the setting is on the Diagnostics screen.
 */
object AutoReportWatcher {
    private val started = AtomicBoolean(false)

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            AppLog.e("AutoReport: the watcher stopped", e)
        })
        AutoReportRunner(WirelessStatus.state, scope, isOn = { isOn(app) }, send = { send(app, it) }).start()
    }

    private fun isOn(context: Context): Boolean = try {
        AutoReportPrefs(context).enabled
    } catch (e: RuntimeException) {
        // Before the first unlock after a boot, private storage cannot be read; nothing is sent then.
        false
    }

    /** The checks the runner leaves to the sender, then the upload. Logs each outcome instead of throwing. */
    private suspend fun send(context: Context, failure: WirelessFailure) {
        val prefs = AutoReportPrefs(context)
        if (!prefs.enabled) {
            AppLog.i("AutoReport: turned off meanwhile; not sending")
            return
        }
        val credential = GitHubReportAuthStore(context).credential
        if (credential == null) {
            AppLog.i("AutoReport: no GitHub sign-in on this unit; not sending (Send to GitHub signs in)")
            return
        }
        val now = System.currentTimeMillis()
        if (!AutoReportRateLimit.allows(prefs.sentTimes, now)) {
            AppLog.i("AutoReport: not sending; at most one report every %d minutes and %d a day",
                AutoReportRateLimit.MIN_GAP_MS / 60_000L, AutoReportRateLimit.PER_DAY)
            return
        }
        if (withContext(Dispatchers.IO) { InternetCheck.state(context) } == InternetCheck.State.NONE) {
            AppLog.i("AutoReport: the car has no internet connection; not sending")
            return
        }
        // Logged before the report is built, so the report itself says why it was sent.
        AppLog.i("AutoReport: sending a report for %s", failure.name)
        val report = withContext(Dispatchers.IO) { ReportSources.buildReport(context) } ?: return
        val result = try {
            upload(UrlConnectionReportHttp(), credential, ReportSources.userAgent(), report, Date(now), failure.name,
                Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())
        } catch (e: IOException) {
            AppLog.w("AutoReport: GitHub could not be reached (%s); not sent", describe(e))
            return
        } catch (e: RuntimeException) {
            // Old HTTP stacks throw more than IOException; none of it may take the app down.
            AppLog.e("AutoReport: sending stopped", e)
            return
        }
        when (result) {
            is UploadResult.Created -> {
                prefs.recordSent(now)
                AppLog.i("AutoReport: the report for %s was uploaded as a secret gist", failure.name)
                showSentNotice(context)
            }
            is UploadResult.CredentialRejected -> AppLog.w(
                "AutoReport: GitHub refused the stored sign-in (HTTP %d); not sent. The sign-in is kept; Send to GitHub signs in again",
                result.status)
            UploadResult.RateLimited -> AppLog.w("AutoReport: GitHub is limiting requests; not sent")
            is UploadResult.Failed -> AppLog.w("AutoReport: GitHub did not accept the report (%s)", result.detail)
        }
    }

    /**
     * Uploads [report] as a secret gist, as "Send to GitHub" does, but named for the automatic report.
     * Throws [IOException] when GitHub cannot be reached.
     */
    internal suspend fun upload(
        http: ReportHttp,
        credential: String,
        userAgent: String,
        report: String,
        now: Date,
        failure: String,
        manufacturer: String,
        model: String,
        io: CoroutineContext = Dispatchers.IO,
    ): UploadResult {
        val body = GitHubGist.body(report, now, manufacturer, model)
            .put("description", AutoReportPolicy.description(now, failure, model))
            .toString()
        val answer = withContext(io) {
            http.post(GitHubGist.URL, GitHubGist.headers(credential, userAgent), ReportHttp.JSON, body)
        }
        return GitHubGist.parseUpload(answer.status, answer.body, answer.headers["x-ratelimit-remaining"])
    }

    /** A Toast: wireless just failed, so the car's own screen (or this app) is what is showing. */
    private fun showSentNotice(context: Context) {
        val text = LocaleHelper.wrapContext(context).getString(R.string.auto_report_sent_notice)
        Handler(Looper.getMainLooper()).post {
            try {
                Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            } catch (e: RuntimeException) {
                AppLog.w("AutoReport: could not show the notice (%s)", e.javaClass.simpleName)
            }
        }
    }

    private fun describe(e: IOException) =
        e.javaClass.simpleName + (e.message?.let { ": " + ReportLogText.safe(it).take(120) } ?: "")
}
