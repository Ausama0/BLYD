package com.andrerinas.openheadunit.utils.report

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** The one kind of request report sending makes, kept behind an interface so tests can answer it. */
interface ReportHttp {
    /** [headers] are keyed in lower case. */
    class Response(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

    /** POSTs [body] and returns whatever status GitHub answered; throws [IOException] when unreachable. */
    @Throws(IOException::class)
    fun post(url: String, headers: Map<String, String>, contentType: String, body: String): Response

    companion object {
        const val FORM = "application/x-www-form-urlencoded"
        const val JSON = "application/json; charset=utf-8"

        fun form(fields: Map<String, String>) =
            fields.entries.joinToString("&") { (k, v) -> IssueLinkBuilder.encode(k) + "=" + IssueLinkBuilder.encode(v) }
    }
}

/**
 * [ReportHttp] over HttpURLConnection, with GitHub's answers read up to [MAX_ANSWER_BYTES].
 *
 * An answer longer than that comes back cut. That is expected for an uploaded report, whose answer
 * repeats the report itself: everything the app reads from it (the status, the headers, the gist's
 * link) is in the first kilobyte, and a car's connection has better uses than downloading its own
 * report again. Callers must not assume a long answer is whole; see [GitHubGist.parseUpload].
 */
class UrlConnectionReportHttp(private val timeoutMs: Int = 15_000) : ReportHttp {
    override fun post(url: String, headers: Map<String, String>, contentType: String, body: String): ReportHttp.Response {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.setRequestProperty("Content-Type", contentType)
            val bytes = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val answer = stream?.use { read(it) }.orEmpty()
            val answerHeaders = HashMap<String, String>()
            connection.headerFields?.forEach { (name, values) ->
                if (name != null) answerHeaders[name.lowercase()] = values?.firstOrNull().orEmpty()
            }
            return ReportHttp.Response(status, answer, answerHeaders)
        } finally {
            connection.disconnect()
        }
    }

    private fun read(stream: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < MAX_ANSWER_BYTES) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    private companion object {
        const val MAX_ANSWER_BYTES = 64 * 1024
    }
}
