package com.andrerinas.openheadunit.utils.report

import android.app.Application
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.CodeResult
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.Failure
import com.andrerinas.openheadunit.utils.report.GitHubDeviceFlow.PollResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** org.json is Android's, so these run under Robolectric. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class GitHubDeviceFlowTest {
    private val forbidden = Regex("(?i)password|passphrase|psk|token|payload|hex")

    private fun failure(result: CodeResult): CodeResult.Failed {
        assertTrue("expected a failure, got $result", result is CodeResult.Failed)
        return (result as CodeResult.Failed).also { assertFalse(it.detail, forbidden.containsMatchIn(it.detail)) }
    }

    private fun failure(result: PollResult): PollResult.Failed {
        assertTrue("expected a failure, got $result", result is PollResult.Failed)
        return (result as PollResult.Failed).also { assertFalse(it.detail, forbidden.containsMatchIn(it.detail)) }
    }

    private fun error(code: String) = """{"error":"$code","error_description":"d","error_uri":"https://docs.github.com"}"""

    // --- device code ---

    @Test fun aDeviceCodeAnswerIsRead() {
        val result = GitHubDeviceFlow.parseDeviceCode(200, """{"device_code":"3584d83530557fdd1f46af8289938c8ef79f9dc5",
            "user_code":"WDJB-MJHT","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}""")
        val code = (result as CodeResult.Ok).code
        assertEquals("3584d83530557fdd1f46af8289938c8ef79f9dc5", code.deviceCode)
        assertEquals("WDJB-MJHT", code.userCode)
        assertEquals("https://github.com/login/device", code.verificationUri)
        assertEquals(900, code.expiresInSeconds)
        assertEquals(5, code.intervalSeconds)
    }

    @Test fun printingADeviceCodeNeverShowsTheCodes() {
        val code = GitHubDeviceFlow.DeviceCode("abcdef0123", "WDJB-MJHT", "https://github.com/login/device", 900, 5)
        assertFalse(code.toString().contains("WDJB"))
        assertFalse(code.toString().contains("abcdef0123"))
        assertFalse(PollResult.Granted("gho_secret", "gist").toString().contains("gho_secret"))
    }

    @Test fun missingTimingsFallBackToGitHubsDefaults() {
        val result = GitHubDeviceFlow.parseDeviceCode(200, """{"device_code":"d","user_code":"U-1","verification_uri":"ftp://x","interval":0}""")
        val code = (result as CodeResult.Ok).code
        assertEquals(900, code.expiresInSeconds)
        assertEquals(1, code.intervalSeconds)
        assertEquals(GitHubDeviceFlow.DEFAULT_VERIFICATION_URI, code.verificationUri)
    }

    @Test fun anUnknownClientIdIsASetupProblem() {
        // What GitHub answers today for a client ID it does not know.
        assertEquals(Failure.NOT_SET_UP, failure(GitHubDeviceFlow.parseDeviceCode(404, """{"error":"Not Found"}""")).failure)
        assertEquals(Failure.NOT_SET_UP, failure(GitHubDeviceFlow.parseDeviceCode(200, """{"error":"Not Found"}""")).failure)
    }

    @Test fun deviceCodeSetupErrors() {
        for (code in listOf("device_flow_disabled", "incorrect_client_credentials", "unsupported_grant_type")) {
            assertEquals(code, Failure.NOT_SET_UP, failure(GitHubDeviceFlow.parseDeviceCode(200, error(code))).failure)
            assertEquals(code, Failure.NOT_SET_UP, failure(GitHubDeviceFlow.parseDeviceCode(400, error(code))).failure)
        }
        assertTrue(failure(GitHubDeviceFlow.parseDeviceCode(200, error("device_flow_disabled"))).detail.contains("device flow"))
    }

    @Test fun deviceCodeAnswersThatCannotBeUsed() {
        assertEquals(Failure.UNEXPECTED, failure(GitHubDeviceFlow.parseDeviceCode(502, "<html>Bad gateway</html>")).failure)
        assertEquals("HTTP 500", failure(GitHubDeviceFlow.parseDeviceCode(500, "{}")).detail)
        assertEquals(Failure.UNEXPECTED, failure(GitHubDeviceFlow.parseDeviceCode(200, """{"user_code":"U-1"}""")).failure)
        assertEquals(Failure.UNEXPECTED, failure(GitHubDeviceFlow.parseDeviceCode(200, error("something_new"))).failure)
    }

    // --- polling for the sign-in ---

    @Test fun aGrantedSignInIsRead() {
        val result = GitHubDeviceFlow.parsePoll(200, """{"access_token":"gho_16C7e42F292c6912E7710c838347Ae178B4a","token_type":"bearer","scope":"gist"}""", 5)
        result as PollResult.Granted
        assertEquals("gho_16C7e42F292c6912E7710c838347Ae178B4a", result.credential)
        assertEquals("gist", result.scopes)
    }

    @Test fun pendingMeansAskAgain() {
        assertEquals(PollResult.Pending, GitHubDeviceFlow.parsePoll(200, error("authorization_pending"), 5))
    }

    @Test fun slowDownUsesGitHubsNewIntervalOrAddsFiveSeconds() {
        assertEquals(PollResult.SlowDown(10), GitHubDeviceFlow.parsePoll(200, """{"error":"slow_down","interval":10}""", 5))
        assertEquals(PollResult.SlowDown(15), GitHubDeviceFlow.parsePoll(200, error("slow_down"), 10))
        // A smaller number than the interval in use never speeds the checks up.
        assertEquals(PollResult.SlowDown(10), GitHubDeviceFlow.parsePoll(200, """{"error":"slow_down","interval":3}""", 5))
    }

    @Test fun anExpiredOrUnknownCodeEndsTheSignIn() {
        for (code in listOf("expired_token", "token_expired", "incorrect_device_code")) {
            assertEquals(code, Failure.EXPIRED, failure(GitHubDeviceFlow.parsePoll(200, error(code), 5)).failure)
        }
    }

    @Test fun cancellingOnGitHubIsDenied() {
        assertEquals(Failure.DENIED, failure(GitHubDeviceFlow.parsePoll(200, error("access_denied"), 5)).failure)
    }

    @Test fun pollSetupErrors() {
        for (code in listOf("incorrect_client_credentials", "device_flow_disabled", "unsupported_grant_type")) {
            assertEquals(code, Failure.NOT_SET_UP, failure(GitHubDeviceFlow.parsePoll(200, error(code), 5)).failure)
        }
        assertEquals(Failure.NOT_SET_UP, failure(GitHubDeviceFlow.parsePoll(404, """{"error":"Not Found"}""", 5)).failure)
    }

    @Test fun pollAnswersThatCannotBeUsed() {
        assertEquals(Failure.UNEXPECTED, failure(GitHubDeviceFlow.parsePoll(200, "not json", 5)).failure)
        assertEquals(Failure.UNEXPECTED, failure(GitHubDeviceFlow.parsePoll(200, "{}", 5)).failure)
        // An unknown code is reported, with the secret-sounding word replaced.
        val odd = failure(GitHubDeviceFlow.parsePoll(400, error("bad_refresh_token_x"), 5))
        assertEquals(Failure.UNEXPECTED, odd.failure)
        assertTrue(odd.detail, odd.detail.contains("bad_refresh_credential_x"))
    }

    // --- the requests ---

    @Test fun formsCarryWhatGitHubAsksFor() {
        assertEquals("client_id=Iv1.abc&scope=gist", ReportHttp.form(GitHubDeviceFlow.deviceCodeForm("Iv1.abc")))
        assertEquals(
            "client_id=Iv1.abc&device_code=d+1&grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code",
            ReportHttp.form(GitHubDeviceFlow.pollForm("Iv1.abc", "d 1")))
    }
}
