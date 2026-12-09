package com.andrerinas.openheadunit.utils.report

import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The secret gist a diagnostic report is uploaded as, and how GitHub's answer is read. */
object GitHubGist {
    const val URL = "https://api.github.com/gists"
    const val API_VERSION = "2022-11-28"

    /** GitHub shows a gist file whole up to 1 MB; stay clear of that. */
    const val MAX_CONTENT_BYTES = 900_000

    sealed class UploadResult {
        data class Created(val htmlUrl: String) : UploadResult()
        /** The stored sign-in is no good (revoked, expired or without the gist scope). */
        data class CredentialRejected(val status: Int) : UploadResult()
        object RateLimited : UploadResult()
        /** [detail] is safe to log and to show. */
        data class Failed(val detail: String) : UploadResult()
    }

    fun fileName(now: Date, zone: TimeZone = TimeZone.getDefault()) =
        "BLYD-report-${format("yyyyMMdd-HHmmss", now, zone)}.txt"

    fun description(now: Date, manufacturer: String, model: String, zone: TimeZone = TimeZone.getDefault()) =
        "BLYD diagnostic report ${format("yyyy-MM-dd HH:mm", now, zone)} ${manufacturer.trim()} ${model.trim()}".trim()

    /** The request body: one private file holding the report, cut to [MAX_CONTENT_BYTES] when needed. */
    fun body(
        report: String,
        now: Date,
        manufacturer: String,
        model: String,
        zone: TimeZone = TimeZone.getDefault(),
        maxBytes: Int = MAX_CONTENT_BYTES,
    ): JSONObject {
        val file = JSONObject().put("content", ReportCapper.cap(report, maxBytes))
        return JSONObject()
            .put("description", description(now, manufacturer, model, zone))
            .put("public", false)
            .put("files", JSONObject().put(fileName(now, zone), file))
    }

    fun headers(credential: String, userAgent: String) = linkedMapOf(
        "Authorization" to "Bearer $credential",
        "Accept" to "application/vnd.github+json",
        "X-GitHub-Api-Version" to API_VERSION,
        "User-Agent" to userAgent,
    )

    /** Where a signed-in driver finds every gist of theirs, for a created gist whose own link could not be read. */
    const val GISTS_PAGE = "https://gist.github.com/"

    // The gist's own page, as GitHub's answer names it near its start. Only gist.github.com is taken,
    // so the page of the account (also an "html_url", further down) can never be mistaken for it.
    // GitHub writes the slashes of a link plainly; a JSON writer may also escape each one, so both
    // spellings are read. Text inside a file's content cannot match: its quotes are all escaped.
    private val HTML_URL = Regex("\"html_url\"\\s*:\\s*\"(https:\\\\?/\\\\?/gist\\.github\\.com(?:\\\\?/[A-Za-z0-9_.-]+)+)\"")
    private val API_GIST = Regex("^https://api\\.github\\.com/gists/([0-9A-Fa-f]+)$")

    /**
     * Reads the answer to a gist upload. [rateLimitRemaining] is the x-ratelimit-remaining header,
     * which tells a 403 for too many requests apart from a 403 for a refused sign-in. [location] is
     * the Location header, which names the new gist too.
     *
     * GitHub's answer to a created gist repeats the whole report after a few hundred bytes of
     * links, so for a long report it is longer than this app reads ([UrlConnectionReportHttp]) and
     * arrives cut: no longer JSON. Up to BLYD 1.0.7 a cut answer was shown as "upload failed"
     * although the gist existed, and every Retry made another copy (three in one minute from one
     * car on 2026-12-08, 257 KB each). So the link is also looked for as text, then in the
     * Location header, and a 201 with neither still counts as sent: 201 is GitHub saying it exists.
     */
    fun parseUpload(status: Int, body: String, rateLimitRemaining: String?, location: String? = null): UploadResult {
        val json = try { JSONObject(body) } catch (_: JSONException) { null }
        val message = json?.optString("message").orEmpty()
        return when {
            status == 201 || status == 200 -> {
                val link = json?.optString("html_url")?.takeIf { it.startsWith("https://") }
                    ?: HTML_URL.find(body)?.groupValues?.get(1)?.replace("\\/", "/")
                    ?: location?.let { API_GIST.find(it.trim()) }?.let { GISTS_PAGE + it.groupValues[1] }
                when {
                    link != null -> UploadResult.Created(link)
                    status == 201 -> UploadResult.Created(GISTS_PAGE)
                    else -> UploadResult.Failed("answer without a link (HTTP $status)")
                }
            }
            status == 401 -> UploadResult.CredentialRejected(status)
            status == 403 || status == 429 ->
                if (status == 429 || rateLimitRemaining == "0" || message.contains("rate limit", ignoreCase = true))
                    UploadResult.RateLimited
                else UploadResult.CredentialRejected(status)
            // GitHub answers 404 when a sign-in lacks the gist scope.
            status == 404 -> UploadResult.CredentialRejected(status)
            else -> UploadResult.Failed(
                "HTTP $status" + if (message.isNotEmpty()) ": " + ReportLogText.safe(message).take(80) else "")
        }
    }

    private fun format(pattern: String, now: Date, zone: TimeZone) =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = zone }.format(now)
}
