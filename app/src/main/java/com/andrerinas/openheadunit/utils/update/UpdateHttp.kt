package com.andrerinas.openheadunit.utils.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException

/** The two kinds of request updates make: a small text answer, and a file download. */
internal object UpdateHttp {
    const val TIMEOUT_MS = 15_000

    class Answer(val status: Int, val body: String, val headers: Map<String, String>) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    /** The server answered [status] where a file was expected. */
    class StatusException(val status: Int) : IOException("HTTP $status")

    /** The file is larger than any BLYD APK should be. */
    class TooLargeException : IOException("file too large")

    /** GETs [url] and returns its answer, read up to [maxBytes]. Throws [IOException] when unreachable. */
    @Throws(IOException::class)
    fun get(url: String, headers: Map<String, String>, maxBytes: Int): Answer {
        val connection = open(url, headers)
        try {
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = stream?.use { readText(it, maxBytes) }.orEmpty()
            val answerHeaders = HashMap<String, String>()
            connection.headerFields?.forEach { (name, values) ->
                if (name != null) answerHeaders[name.lowercase()] = values?.firstOrNull().orEmpty()
            }
            return Answer(status, body, answerHeaders)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Downloads [url] into [target] and returns the SHA-256 of what was written. [onProgress] gets
     * 0–100, or -1 while the size is unknown ([expectedSize] is used when the server gives none).
     * Throws [CancellationException] as soon as [cancelled] says so; [target] is then incomplete.
     */
    @Throws(IOException::class)
    fun download(
        url: String,
        headers: Map<String, String>,
        target: File,
        expectedSize: Long,
        maxBytes: Long,
        onProgress: (Int) -> Unit,
        cancelled: () -> Boolean,
    ): String {
        val connection = open(url, headers)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw StatusException(status)
            val length = connection.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
            val total = if (length > 0) length else expectedSize
            if (total > maxBytes) throw TooLargeException()
            val digest = Sha256Sums.newDigest()
            var written = 0L
            var lastPercent = Int.MIN_VALUE
            connection.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw CancellationException("download cancelled")
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        written += n
                        if (written > maxBytes) throw TooLargeException()
                        val percent = if (total > 0) ((written * 100L) / total).toInt().coerceIn(0, 100) else -1
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                    out.flush()
                    try {
                        out.fd.sync()
                    } catch (e: IOException) {
                        UpdateLog.w("could not flush the download to storage (${e.javaClass.simpleName})")
                    }
                }
            }
            if (length > 0 && written != length) throw IOException("download ended after $written of $length bytes")
            return Sha256Sums.format(digest.digest())
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.requestMethod = "GET"
        connection.useCaches = false
        // https→https redirects (GitHub's asset links go to its file host) are followed; Android's
        // HttpURLConnection never follows one that changes the protocol.
        connection.instanceFollowRedirects = true
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }

    private fun readText(stream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > maxBytes) throw TooLargeException()
        }
        return out.toString("UTF-8")
    }
}
