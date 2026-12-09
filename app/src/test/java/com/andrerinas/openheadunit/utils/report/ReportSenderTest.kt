package com.andrerinas.openheadunit.utils.report

import android.app.Application
import android.content.Context
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.Failure
import com.andrerinas.openheadunit.utils.report.ReportSender.Outcome
import com.andrerinas.openheadunit.utils.report.ReportSender.Step
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import java.net.UnknownHostException
import java.util.Date
import kotlin.coroutines.EmptyCoroutineContext

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class ReportSenderTest {
    private class Call(val url: String, val headers: Map<String, String>, val contentType: String, val body: String)

    private class FakeHttp : ReportHttp {
        val calls = ArrayList<Call>()
        private val answers = ArrayDeque<() -> ReportHttp.Response>()

        fun answer(status: Int, body: String, headers: Map<String, String> = emptyMap()) =
            apply { answers.addLast { ReportHttp.Response(status, body, headers) } }

        fun fail(e: IOException) = apply { answers.addLast { throw e } }

        override fun post(url: String, headers: Map<String, String>, contentType: String, body: String): ReportHttp.Response {
            calls.add(Call(url, headers, contentType, body))
            check(answers.isNotEmpty()) { "unexpected request to $url" }
            return answers.removeFirst()()
        }
    }

    private class MemoryStore(override var credential: String? = null) : ReportCredentialStore {
        override fun save(credential: String) { this.credential = credential }
        override fun forget() { credential = null }
    }

    private val http = FakeHttp()
    private val sleeps = ArrayList<Long>()
    private var now = 0L
    private val steps = ArrayList<Step>()

    private fun sender(store: ReportCredentialStore) = ReportSender(
        http, store, CLIENT_ID, "BLYD/1.0.0",
        io = EmptyCoroutineContext,
        sleep = { sleeps.add(it); now += it },
        clock = { now },
    )

    private fun send(store: ReportCredentialStore) = runBlocking {
        sender(store).send(REPORT, Date(1796220189000L), "BYD", "DiLink 5.0") { steps.add(it) }
    }

    private fun deviceCode(interval: Int = 5, expiresIn: Int = 900) = """{"device_code":"$DEVICE_CODE","user_code":"$USER_CODE",
        "verification_uri":"https://github.com/login/device","expires_in":$expiresIn,"interval":$interval}"""

    private fun error(code: String) = """{"error":"$code"}"""
    private val granted = """{"access_token":"$NEW_CREDENTIAL","token_type":"bearer","scope":"gist"}"""
    private val created = """{"html_url":"https://gist.github.com/aa5a315d61ae9438b18d"}"""
    private val gists get() = http.calls.filter { it.url == GitHubGist.URL }

    @Before fun quietLog() {
        AppLog.init(null)
        ShadowLog.clear()
    }

    @Test fun aStoredSignInUploadsStraightAway() {
        http.answer(201, created)
        val outcome = send(MemoryStore(STORED_CREDENTIAL))
        assertEquals(Outcome.Sent("https://gist.github.com/aa5a315d61ae9438b18d"), outcome)
        assertEquals(1, http.calls.size)
        val call = http.calls.single()
        assertEquals("Bearer $STORED_CREDENTIAL", call.headers["Authorization"])
        assertEquals("application/vnd.github+json", call.headers["Accept"])
        assertEquals("2022-11-28", call.headers["X-GitHub-Api-Version"])
        assertEquals("BLYD/1.0.0", call.headers["User-Agent"])
        assertTrue(call.contentType.startsWith("application/json"))
        val body = JSONObject(call.body)
        assertEquals(false, body.getBoolean("public"))
        assertEquals(REPORT, body.getJSONObject("files").getJSONObject(body.getJSONObject("files").keys().next()).getString("content"))
        assertEquals(listOf<Step>(Step.Uploading), steps)
        assertTrue(sleeps.isEmpty())
    }

    /** The car's own case on 2026-12-08: a long report, whose answer arrives cut, is sent once and says so. */
    @Test fun aCutAnswerToALongReportIsSentNotFailed() {
        val cut = """{"url":"https://api.github.com/gists/aa5a315d61ae9438b18d","html_url":"https://gist.github.com/someone/aa5a315d61ae9438b18d","files":{"r.txt":{"content":"BLYD 1.0.7 report, cut he"""
        http.answer(201, cut, mapOf("location" to "https://api.github.com/gists/aa5a315d61ae9438b18d"))
        assertEquals(Outcome.Sent("https://gist.github.com/someone/aa5a315d61ae9438b18d"), send(MemoryStore(STORED_CREDENTIAL)))
        assertEquals(1, http.calls.size)
        // And with nothing but the header to go by.
        http.answer(201, "", mapOf("location" to "https://api.github.com/gists/aa5a315d61ae9438b18d"))
        assertEquals(Outcome.Sent("https://gist.github.com/aa5a315d61ae9438b18d"), send(MemoryStore(STORED_CREDENTIAL)))
    }

    @Test fun withoutASignInTheDeviceFlowRunsThenUploads() {
        http.answer(200, deviceCode())
            .answer(200, error("authorization_pending"))
            .answer(200, """{"error":"slow_down","interval":10}""")
            .answer(200, error("authorization_pending"))
            .answer(200, granted)
            .answer(201, created)
        val store = MemoryStore()
        val outcome = send(store)

        assertTrue(outcome is Outcome.Sent)
        assertEquals(NEW_CREDENTIAL, store.credential)
        // Waits the interval before every check, and longer once GitHub asks.
        assertEquals(listOf(5_000L, 5_000L, 10_000L, 10_000L), sleeps)

        val codeRequest = http.calls[0]
        assertEquals(GitHubDeviceFlow.DEVICE_CODE_URL, codeRequest.url)
        assertEquals("client_id=$CLIENT_ID&scope=gist", codeRequest.body)
        assertEquals("application/json", codeRequest.headers["Accept"])
        assertEquals(ReportHttp.FORM, codeRequest.contentType)
        val poll = http.calls[1]
        assertEquals(GitHubDeviceFlow.ACCESS_URL, poll.url)
        assertTrue(poll.body.contains("device_code=$DEVICE_CODE"))
        assertTrue(poll.body.contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
        assertEquals("Bearer $NEW_CREDENTIAL", gists.single().headers["Authorization"])

        assertEquals(Step.RequestingCode, steps[0])
        val enter = steps[1] as Step.EnterCode
        assertEquals(USER_CODE, enter.userCode)
        assertEquals("https://github.com/login/device", enter.verificationUri)
        assertEquals(Step.Uploading, steps[2])
        assertEquals(3, steps.size)
    }

    @Test fun aRefusedStoredSignInIsForgottenAndReplacedOnce() {
        http.answer(401, """{"message":"Bad credentials"}""")
            .answer(200, deviceCode())
            .answer(200, granted)
            .answer(201, created)
        val store = MemoryStore(STORED_CREDENTIAL)
        val outcome = send(store)
        assertTrue(outcome is Outcome.Sent)
        assertEquals(NEW_CREDENTIAL, store.credential)
        assertEquals(listOf("Bearer $STORED_CREDENTIAL", "Bearer $NEW_CREDENTIAL"), gists.map { it.headers["Authorization"] })
    }

    @Test fun aNewSignInThatIsAlsoRefusedStops() {
        http.answer(403, """{"message":"Bad credentials"}""")
            .answer(200, deviceCode())
            .answer(200, granted)
            .answer(401, """{"message":"Bad credentials"}""")
        val store = MemoryStore(STORED_CREDENTIAL)
        assertEquals(Outcome.SignInRefused, send(store))
        assertNull(store.credential)
        assertEquals(2, gists.size)
    }

    @Test fun anExpiredCodeEndsTheSend() {
        http.answer(200, deviceCode()).answer(200, error("authorization_pending")).answer(200, error("expired_token"))
        val store = MemoryStore()
        val outcome = send(store)
        assertEquals(Failure.EXPIRED, (outcome as Outcome.SignInFailed).failure)
        assertNull(store.credential)
        assertTrue(gists.isEmpty())
    }

    @Test fun theCarStopsCheckingWhenTheCodeRunsOut() {
        http.answer(200, deviceCode(interval = 5, expiresIn = 12))
            .answer(200, error("authorization_pending"))
            .answer(200, error("authorization_pending"))
        val outcome = send(MemoryStore())
        assertEquals(Failure.EXPIRED, (outcome as Outcome.SignInFailed).failure)
        // Checks at 5 s and 10 s; at 15 s the code is gone, so no third check.
        assertEquals(3, http.calls.size)
    }

    @Test fun cancellingOnGitHubIsReported() {
        http.answer(200, deviceCode()).answer(200, error("access_denied"))
        assertEquals(Failure.DENIED, (send(MemoryStore()) as Outcome.SignInFailed).failure)
    }

    @Test fun anUnknownClientIdIsASetupProblem() {
        http.answer(404, """{"error":"Not Found"}""")
        val outcome = send(MemoryStore())
        assertEquals(Failure.NOT_SET_UP, (outcome as Outcome.SignInFailed).failure)
        assertEquals(1, http.calls.size)
    }

    @Test fun aMomentaryDropWhileWaitingIsRidden() {
        http.answer(200, deviceCode())
            .fail(IOException("reset"))
            .fail(IOException("reset"))
            .answer(200, granted)
            .answer(201, created)
        assertTrue(send(MemoryStore()) is Outcome.Sent)
    }

    @Test fun noInternetIsUnreachable() {
        http.fail(UnknownHostException("Unable to resolve host \"api.github.com\""))
        val outcome = send(MemoryStore(STORED_CREDENTIAL))
        assertTrue((outcome as Outcome.Unreachable).detail.startsWith("UnknownHostException"))
    }

    @Test fun aLimitIsNotMistakenForARefusedSignIn() {
        http.answer(403, """{"message":"API rate limit exceeded"}""", mapOf("x-ratelimit-remaining" to "0"))
        val store = MemoryStore(STORED_CREDENTIAL)
        assertEquals(Outcome.RateLimited, send(store))
        assertEquals(STORED_CREDENTIAL, store.credential)
    }

    @Test fun theLogNeverHoldsCodesOrSecretWords() {
        http.answer(401, """{"message":"Bad credentials"}""")
            .answer(200, deviceCode())
            .answer(200, """{"error":"slow_down","interval":10}""")
            .answer(200, granted)
            .answer(201, created)
        send(MemoryStore(STORED_CREDENTIAL))
        val logged = ShadowLog.getLogsForTag(AppLog.TAG).map { it.msg }.filter { "GitHubReport" in it }
        assertTrue(logged.toString(), logged.size >= 5)
        for (line in logged) {
            for (secret in listOf(USER_CODE, DEVICE_CODE, STORED_CREDENTIAL, NEW_CREDENTIAL)) {
                assertFalse(line, line.contains(secret))
            }
            assertFalse(line, Regex("(?i)\\b(password|passphrase|psk|token|private.?key|payload|hex)\\b").containsMatchIn(line))
            assertFalse(line, Regex("(?i)password|passphrase|psk|token|payload|hex").containsMatchIn(line))
        }
    }

    @Test fun theStoreKeepsItsOwnPrivateFile() {
        val context = RuntimeEnvironment.getApplication()
        val store = GitHubReportAuthStore(context)
        store.forget()
        assertFalse(store.isSignedIn)
        store.save("gho_saved")
        assertEquals("gho_saved", GitHubReportAuthStore(context).credential)
        assertEquals("gho_saved", context.getSharedPreferences("github_report_auth", Context.MODE_PRIVATE).getString("credential", null))
        store.forget()
        assertNull(GitHubReportAuthStore(context).credential)
    }

    private companion object {
        const val CLIENT_ID = "Iv1.testclient"
        const val DEVICE_CODE = "3584d83530557fdd1f46af8289938c8ef79f9dc5"
        const val USER_CODE = "WDJB-MJHT"
        const val STORED_CREDENTIAL = "gho_stored0000000000000000000000000000"
        const val NEW_CREDENTIAL = "gho_fresh11111111111111111111111111111"
        const val REPORT = "BLYD 1.0.0 · diagnostic report\nAndroid=10; API=29\n--- Recent app logs (up to 6000 lines) ---\nline\n"
    }
}
