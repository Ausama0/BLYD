package com.andrerinas.openheadunit.utils.report

import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.CodeResult
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.Failure
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.PollResult
import com.andrerinas.openheadunit.utils.report.GitHubGist.UploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Date
import kotlin.coroutines.CoroutineContext

/**
 * Uploads a diagnostic report as a secret gist, signing in with GitHub's device flow when there is
 * no stored sign-in, or when GitHub refuses the stored one (once per send).
 *
 * [onStep] is called on the caller's dispatcher; network calls run on [io]. Cancelling the caller
 * stops the wait for the code between checks.
 */
class ReportSender(
    private val http: ReportHttp,
    private val store: ReportCredentialStore,
    private val clientId: String,
    private val userAgent: String,
    private val io: CoroutineContext = Dispatchers.IO,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    sealed class Step {
        object RequestingCode : Step()
        /** Show [userCode] and a way to [verificationUri]; the car is checking every few seconds. */
        class EnterCode(val userCode: String, val verificationUri: String) : Step()
        object Uploading : Step()
    }

    sealed class Outcome {
        data class Sent(val htmlUrl: String) : Outcome()
        data class SignInFailed(val failure: Failure, val detail: String) : Outcome()
        /** GitHub refused even a sign-in made moments ago. */
        object SignInRefused : Outcome()
        object RateLimited : Outcome()
        data class UploadFailed(val detail: String) : Outcome()
        /** No answer from GitHub at all: no route, no name lookup, or a timeout. */
        data class Unreachable(val detail: String) : Outcome()
    }

    private sealed class SignIn {
        class Done(val credential: String) : SignIn()
        class Stopped(val outcome: Outcome) : SignIn()
    }

    suspend fun send(report: String, now: Date, manufacturer: String, model: String, onStep: (Step) -> Unit): Outcome {
        val body = GitHubGist.body(report, now, manufacturer, model).toString()
        var signedInNow = false
        try {
            while (true) {
                var credential = store.credential
                if (credential == null) {
                    when (val signIn = signIn(onStep)) {
                        is SignIn.Done -> credential = signIn.credential
                        is SignIn.Stopped -> return signIn.outcome
                    }
                    signedInNow = true
                }
                onStep(Step.Uploading)
                AppLog.i("GitHubReport: uploading the report (%d characters)", body.length)
                val answer = withContext(io) {
                    http.post(GitHubGist.URL, GitHubGist.headers(credential, userAgent), ReportHttp.JSON, body)
                }
                when (val result = GitHubGist.parseUpload(
                    answer.status, answer.body, answer.headers["x-ratelimit-remaining"], answer.headers["location"])) {
                    is UploadResult.Created -> {
                        AppLog.i("GitHubReport: report uploaded as a secret gist")
                        return Outcome.Sent(result.htmlUrl)
                    }
                    is UploadResult.CredentialRejected -> {
                        store.forget()
                        if (signedInNow) {
                            AppLog.w("GitHubReport: GitHub refused a new sign-in (HTTP %d)", result.status)
                            return Outcome.SignInRefused
                        }
                        AppLog.w("GitHubReport: GitHub refused the stored sign-in (HTTP %d); signing in again", result.status)
                    }
                    UploadResult.RateLimited -> {
                        AppLog.w("GitHubReport: GitHub is limiting requests")
                        return Outcome.RateLimited
                    }
                    is UploadResult.Failed -> {
                        AppLog.w("GitHubReport: upload failed: %s", result.detail)
                        return Outcome.UploadFailed(result.detail)
                    }
                }
            }
        } catch (e: IOException) {
            val detail = describe(e)
            AppLog.w("GitHubReport: GitHub could not be reached: %s", detail)
            return Outcome.Unreachable(detail)
        }
    }

    private suspend fun signIn(onStep: (Step) -> Unit): SignIn {
        onStep(Step.RequestingCode)
        AppLog.i("GitHubReport: asking GitHub for a sign-in code")
        val answer = withContext(io) {
            http.post(GitHubDeviceFlow.DEVICE_CODE_URL, formHeaders(), ReportHttp.FORM,
                ReportHttp.form(GitHubDeviceFlow.deviceCodeForm(clientId)))
        }
        val code = when (val result = GitHubDeviceFlow.parseDeviceCode(answer.status, answer.body)) {
            is CodeResult.Ok -> result.code
            is CodeResult.Failed -> {
                AppLog.w("GitHubReport: no sign-in code: %s", result.detail)
                return SignIn.Stopped(Outcome.SignInFailed(result.failure, result.detail))
            }
        }
        onStep(Step.EnterCode(code.userCode, code.verificationUri))
        AppLog.i("GitHubReport: waiting for the code to be entered on a phone (expires in %ds, checking every %ds)",
            code.expiresInSeconds, code.intervalSeconds)
        val deadline = clock() + code.expiresInSeconds * 1000L
        var interval = code.intervalSeconds
        var misses = 0
        while (true) {
            sleep(interval * 1000L)
            if (clock() >= deadline) {
                AppLog.w("GitHubReport: the sign-in code expired before it was entered")
                return SignIn.Stopped(Outcome.SignInFailed(Failure.EXPIRED, "code expired"))
            }
            val poll = try {
                withContext(io) {
                    http.post(GitHubDeviceFlow.ACCESS_URL, formHeaders(), ReportHttp.FORM,
                        ReportHttp.form(GitHubDeviceFlow.pollForm(clientId, code.deviceCode)))
                }
            } catch (e: IOException) {
                // A car's connection drops for a moment now and then; one missed check is no reason to stop.
                if (++misses >= MAX_MISSED_CHECKS) throw e
                AppLog.w("GitHubReport: one sign-in check failed (%s); checking again", describe(e))
                continue
            }
            misses = 0
            when (val result = GitHubDeviceFlow.parsePoll(poll.status, poll.body, interval)) {
                is PollResult.Granted -> {
                    store.save(result.credential)
                    AppLog.i("GitHubReport: signed in to GitHub (scope: %s)", ReportLogText.safe(result.scopes).take(40))
                    return SignIn.Done(result.credential)
                }
                PollResult.Pending -> Unit
                is PollResult.SlowDown -> {
                    interval = result.intervalSeconds
                    AppLog.i("GitHubReport: GitHub asked for slower checks; every %ds now", interval)
                }
                is PollResult.Failed -> {
                    AppLog.w("GitHubReport: sign-in stopped: %s", result.detail)
                    return SignIn.Stopped(Outcome.SignInFailed(result.failure, result.detail))
                }
            }
        }
    }

    private fun formHeaders() = linkedMapOf("Accept" to "application/json", "User-Agent" to userAgent)

    private fun describe(e: IOException) =
        e.javaClass.simpleName + (e.message?.let { ": " + ReportLogText.safe(it).take(120) } ?: "")

    private companion object {
        const val MAX_MISSED_CHECKS = 3
    }
}
