package com.andrerinas.openheadunit.utils.report

import android.app.Application
import com.andrerinas.openheadunit.utils.report.GitHubGist.UploadResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.Date
import java.util.TimeZone

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class GitHubGistTest {
    private val utc = TimeZone.getTimeZone("UTC")
    /** 2026-12-02 14:03:09 UTC. */
    private val now = Date(1796220189000L)

    @Test fun theBodyIsOneSecretFileNamedLikeASavedReport() {
        val report = "BLYD 1.0.0 · diagnostic report\nAndroid=10; API=29\n"
        // Round-trip through text, as it is sent.
        val body = JSONObject(GitHubGist.body(report, now, "BYD", "DiLink 5.0", utc).toString())
        assertEquals("BLYD diagnostic report 2026-12-02 14:03 BYD DiLink 5.0", body.getString("description"))
        assertEquals(false, body.getBoolean("public"))
        val files = body.getJSONObject("files")
        assertEquals(listOf("BLYD-report-20261202-140309.txt"), files.keys().asSequence().toList())
        assertEquals(report, files.getJSONObject("BLYD-report-20261202-140309.txt").getString("content"))
        assertEquals(3, body.length())
    }

    @Test fun aBlankModelLeavesNoTrailingSpace() {
        assertEquals("BLYD diagnostic report 2026-12-02 14:03 BYD", GitHubGist.description(now, "BYD", " ", utc))
    }

    @Test fun aHugeReportIsCappedInTheBody() {
        val head = "BLYD 1.0.0 · diagnostic report\n--- Recent app logs (up to 6000 lines) ---\n"
        val report = head + (1..20_000).joinToString("\n") { "line $it ".padEnd(80, 'x') }
        val content = GitHubGist.body(report, now, "BYD", "X", utc).getJSONObject("files")
            .getJSONObject(GitHubGist.fileName(now, utc)).getString("content")
        assertTrue(ReportCapper.bytes(content) <= GitHubGist.MAX_CONTENT_BYTES)
        assertTrue(content.startsWith(head))
        assertTrue(content.endsWith("line 20000 ".padEnd(80, 'x')))
    }

    @Test fun headersFollowGitHubsRestApi() {
        assertEquals(mapOf(
            "Authorization" to "Bearer gho_x",
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to "BLYD/1.0.0",
        ), GitHubGist.headers("gho_x", "BLYD/1.0.0"))
    }

    @Test fun aCreatedGistGivesItsLink() {
        val result = GitHubGist.parseUpload(201, """{"id":"aa5a315d61ae9438b18d","html_url":"https://gist.github.com/aa5a315d61ae9438b18d","public":false}""", "4999")
        assertEquals(UploadResult.Created("https://gist.github.com/aa5a315d61ae9438b18d"), result)
        assertTrue(GitHubGist.parseUpload(201, "{}", null) is UploadResult.Failed)
    }

    @Test fun aRefusedSignInIsToldApartFromALimit() {
        val bad = """{"message":"Bad credentials","documentation_url":"https://docs.github.com/rest","status":"401"}"""
        assertEquals(UploadResult.CredentialRejected(401), GitHubGist.parseUpload(401, bad, "59"))
        assertEquals(UploadResult.CredentialRejected(403), GitHubGist.parseUpload(403, bad, "59"))
        // Without the gist scope GitHub hides the endpoint.
        assertEquals(UploadResult.CredentialRejected(404), GitHubGist.parseUpload(404, """{"message":"Not Found"}""", "59"))
        assertEquals(UploadResult.RateLimited, GitHubGist.parseUpload(403, """{"message":"API rate limit exceeded for user."}""", "0"))
        assertEquals(UploadResult.RateLimited, GitHubGist.parseUpload(403, """{"message":"You have exceeded a secondary rate limit."}""", "12"))
        assertEquals(UploadResult.RateLimited, GitHubGist.parseUpload(429, "", null))
    }

    @Test fun otherFailuresSayWhatGitHubSaid() {
        val result = GitHubGist.parseUpload(422, """{"message":"Validation Failed: token payload too big"}""", null)
        result as UploadResult.Failed
        assertTrue(result.detail, result.detail.startsWith("HTTP 422: Validation Failed"))
        assertFalse(result.detail, Regex("(?i)token|payload").containsMatchIn(result.detail))
        assertEquals(UploadResult.Failed("HTTP 500"), GitHubGist.parseUpload(500, "<html></html>", null))
    }
}
