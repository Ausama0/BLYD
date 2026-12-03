package com.andrerinas.openheadunit.utils.report

import android.app.Application
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.WirelessStatus
import com.andrerinas.openheadunit.utils.WirelessStatus.Problem
import com.andrerinas.openheadunit.utils.WirelessStatus.Step
import com.andrerinas.openheadunit.utils.report.AutoReportDetectorTest.Companion.connected
import com.andrerinas.openheadunit.utils.report.AutoReportDetectorTest.Companion.state
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowLog
import java.util.Date
import kotlin.coroutines.EmptyCoroutineContext

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class AutoReportRunnerTest {
    private val states = MutableStateFlow(WirelessStatus.State())
    private val sent = ArrayList<String>()
    /** One per wait the runner started; completing it ends that wait. */
    private val waits = ArrayList<CompletableDeferred<Unit>>()
    private val waited = ArrayList<Long>()
    private var on = true

    private val joinFailed = state(failed = setOf(Step.PHONE_JOINED), problems = listOf(Problem.PHONE_JOIN_FAILED), at = 1)

    @Before fun quietLog() {
        AppLog.init(null)
        ShadowLog.clear()
    }

    /** Runs [test] against a runner watching [states], all on this thread, with the waits held by hand. */
    private fun watch(test: suspend () -> Unit): Unit = runBlocking {
        AutoReportRunner(
            states, this,
            isOn = { on },
            send = { sent.add(it.name) },
            waitMs = 25_000L,
            sleep = { ms ->
                waited.add(ms)
                CompletableDeferred<Unit>().also { waits.add(it) }.await()
            },
        ).start()
        settle()
        test()
        coroutineContext.cancelChildren()
    }

    /** Lets the collector and any wait catch up with what the test just did. */
    private suspend fun settle() = repeat(20) { yield() }

    @Test fun aFailureIsSentAfterTheWait() {
        watch {
            states.value = joinFailed
            settle()
            assertEquals(listOf(25_000L), waited)
            assertTrue("nothing is sent before the wait is over", sent.isEmpty())
            waits.single().complete(Unit)
            settle()
            assertEquals(listOf("PHONE_JOIN_FAILED"), sent)
        }
    }

    @Test fun connectingDuringTheWaitCancelsTheReport() {
        watch {
            states.value = joinFailed
            settle()
            states.value = connected(at = 2)
            settle()
            // The session ends again before the wait would have; the cancelled wait must stay cancelled.
            states.value = state(at = 3)
            settle()
            waits.single().complete(Unit)
            settle()
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun aFailureDuringTheWaitIsCoveredByTheReportOnItsWay() {
        watch {
            states.value = state(failed = setOf(Step.NETWORK_READY), problems = listOf(Problem.NO_NETWORK_FOR_PHONE), at = 1)
            settle()
            states.value = state(
                failed = setOf(Step.NETWORK_READY, Step.CONNECTED),
                problems = listOf(Problem.NO_NETWORK_FOR_PHONE, Problem.PHONE_NEVER_CONNECTED),
                at = 2,
            )
            settle()
            assertEquals(1, waits.size)
            waits.single().complete(Unit)
            settle()
            assertEquals(listOf("NO_NETWORK_FOR_PHONE"), sent)
        }
    }

    @Test fun theSameFailureIsSentAgainOnlyAfterWirelessConnected() {
        watch {
            states.value = joinFailed
            settle()
            waits[0].complete(Unit)
            settle()
            // The route arms again and fails the same way: no second report.
            states.value = state(problems = listOf(Problem.PHONE_JOIN_FAILED), at = 2)
            settle()
            states.value = joinFailed.copy(updatedAt = 3)
            settle()
            assertEquals(1, waits.size)
            // A session, then the same failure on the next drive: reported again.
            states.value = connected(at = 4)
            settle()
            states.value = state(at = 5)
            settle()
            states.value = joinFailed.copy(updatedAt = 6)
            settle()
            assertEquals(2, waits.size)
            waits[1].complete(Unit)
            settle()
            assertEquals(listOf("PHONE_JOIN_FAILED", "PHONE_JOIN_FAILED"), sent)
        }
    }

    @Test fun withTheSettingOffNothingWaitsOrSends() {
        on = false
        watch {
            states.value = joinFailed
            settle()
            assertTrue(waited.isEmpty())
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun theGistIsSecretAndNamedForTheFailure() {
        var request: String? = null
        var authorization: String? = null
        val http = object : ReportHttp {
            override fun post(url: String, headers: Map<String, String>, contentType: String, body: String): ReportHttp.Response {
                assertEquals(GitHubGist.URL, url)
                request = body
                authorization = headers["Authorization"]
                return ReportHttp.Response(201, """{"html_url":"https://gist.github.com/aa5a315d61ae9438b18d"}""")
            }
        }
        val result = runBlocking {
            AutoReportWatcher.upload(http, "stored-sign-in", "BLYD/1.0.0", "the report", Date(1_796_292_180_000L),
                "PHONE_JOIN_FAILED", "BYD", "DiLink 5.0", EmptyCoroutineContext)
        }
        assertEquals(GitHubGist.UploadResult.Created("https://gist.github.com/aa5a315d61ae9438b18d"), result)
        assertEquals("Bearer stored-sign-in", authorization)
        val body = JSONObject(request!!)
        assertEquals(false, body.getBoolean("public"))
        val description = body.getString("description")
        assertTrue(description, description.startsWith("BLYD automatic report "))
        assertTrue(description, description.endsWith(" PHONE_JOIN_FAILED DiLink 5.0"))
        val files = body.getJSONObject("files")
        assertEquals("the report", files.getJSONObject(files.keys().next()).getString("content"))
    }

    @Test fun aRefusedSignInComesBackAsRefused() {
        val http = object : ReportHttp {
            override fun post(url: String, headers: Map<String, String>, contentType: String, body: String) =
                ReportHttp.Response(401, """{"message":"Bad credentials"}""")
        }
        val result = runBlocking {
            AutoReportWatcher.upload(http, "stored-sign-in", "BLYD/1.0.0", "the report", Date(), "PHONE_JOIN_FAILED",
                "BYD", "DiLink 5.0", EmptyCoroutineContext)
        }
        // The automatic path has no store to forget it from; it only logs.
        assertEquals(GitHubGist.UploadResult.CredentialRejected(401), result)
    }
}
