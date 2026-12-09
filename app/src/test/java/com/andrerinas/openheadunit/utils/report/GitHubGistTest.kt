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
    }

    /**
     * What a car got on 2026-12-08: the answer to a 257 KB report is 264 KB, the app read less, and
     * the cut text is not JSON. The gist existed; the car said the upload had failed, three times.
     */
    @Test fun aLongReportsAnswerArrivesCutAndStillGivesItsLink() {
        // GitHub's own order and spelling, from the answer to that report: the link comes before
        // the files, about 500 bytes in, and its slashes are written plainly.
        val id = "3ada6c55173ad22ba6fce51c45386c7c"
        val content = JSONObject.quote(
            "line with a \"quoted\" word and \"html_url\":\"https://gist.github.com/not/this\"\n".repeat(4000))
        val whole = "{\"url\":\"https://api.github.com/gists/$id\"," +
            "\"forks_url\":\"https://api.github.com/gists/$id/forks\",\"id\":\"$id\"," +
            "\"git_pull_url\":\"https://gist.github.com/$id.git\"," +
            "\"html_url\":\"https://gist.github.com/someone/$id\"," +
            "\"files\":{\"BLYD-report.txt\":{\"filename\":\"BLYD-report.txt\",\"content\":$content}}," +
            "\"owner\":{\"html_url\":\"https://github.com/someone\"}}"
        // The stand-in is an answer the old code read correctly when it arrived whole.
        assertEquals("https://gist.github.com/someone/$id", JSONObject(whole).getString("html_url"))
        val cut = whole.take(64 * 1024)
        assertTrue(whole.length > cut.length)
        assertEquals(
            UploadResult.Created("https://gist.github.com/someone/$id"),
            GitHubGist.parseUpload(201, cut, "4999"))
    }

    @Test fun aLinkWrittenWithEscapedSlashesIsReadToo() {
        val body = """{"id":"0123abcd","html_url":"https:\/\/gist.github.com\/someone\/0123abcd","files":{"r.txt":{"content":"cut he"""
        assertEquals(
            UploadResult.Created("https://gist.github.com/someone/0123abcd"),
            GitHubGist.parseUpload(201, body, null))
    }

    @Test fun onlyAGistAddressIsTakenFromACutAnswer() {
        val body = """{"html_url":"https://example.com/someone/0123abcd","files":{"r.txt":{"content":"cut he"""
        assertEquals(UploadResult.Created(GitHubGist.GISTS_PAGE), GitHubGist.parseUpload(201, body, null))
    }

    @Test fun theReportsOwnTextIsNeverTakenForTheLink() {
        // Cut before the real link could be read whole: only text that the report itself carried is left.
        val body = """{"files":{"r.txt":{"content":"see \"html_url\":\"https://gist.github.com/not/this\" and more"""
        assertEquals(UploadResult.Created(GitHubGist.GISTS_PAGE), GitHubGist.parseUpload(201, body, null))
    }

    @Test fun theLocationHeaderNamesTheGistWhenTheAnswerDoesNot() {
        assertEquals(
            UploadResult.Created("https://gist.github.com/aa5a315d61ae9438b18d"),
            GitHubGist.parseUpload(201, "", null, "https://api.github.com/gists/aa5a315d61ae9438b18d"))
        // Only GitHub's own address for a gist is believed.
        assertEquals(
            UploadResult.Created(GitHubGist.GISTS_PAGE),
            GitHubGist.parseUpload(201, "", null, "https://example.com/gists/aa5a315d61ae9438b18d"))
    }

    @Test fun createdWithoutAnyLinkIsStillSentAndAnOkWithoutOneIsNot() {
        // 201 is GitHub saying the gist exists: calling it a failure makes the driver send it again.
        assertEquals(UploadResult.Created(GitHubGist.GISTS_PAGE), GitHubGist.parseUpload(201, "{}", null))
        assertTrue(GitHubGist.parseUpload(200, "{}", null) is UploadResult.Failed)
        assertTrue(GitHubGist.parseUpload(200, "<html>sign in to the network</html>", null) is UploadResult.Failed)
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
