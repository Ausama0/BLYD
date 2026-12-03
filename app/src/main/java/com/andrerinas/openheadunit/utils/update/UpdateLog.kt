package com.andrerinas.openheadunit.utils.update

import com.andrerinas.openheadunit.utils.AppLog

/**
 * Update logging. Every line starts with "Update:" and is scrubbed of words diagnostic reports must
 * never contain, since some of the text (exception and installer messages) comes from elsewhere.
 */
internal object UpdateLog {
    private val SCRUB = Regex("(?i)password|passphrase|psk|token|payload|hex")

    fun scrub(text: String): String = SCRUB.replace(text, "***")

    fun i(msg: String) = AppLog.i(scrub("Update: $msg"))

    fun w(msg: String) = AppLog.w(scrub("Update: $msg"))

    private val LINK = Regex("https?://\\S+")

    /**
     * A throwable as "Type: message", never its stack. Links are dropped from the message: after a
     * redirect they can be signed, single-use download links that have no place in a report.
     */
    fun describe(e: Throwable): String {
        val message = e.message?.let { LINK.replace(it, "<link>") }?.take(200)
        return if (message.isNullOrBlank()) e.javaClass.simpleName else "${e.javaClass.simpleName}: $message"
    }
}
