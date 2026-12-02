package com.andrerinas.openheadunit.utils.report

/**
 * Keeps text that came from GitHub fit for the app log.
 *
 * The diagnostic report drops every log line that names a kind of secret (see
 * DiagnosticReportRedactor), so a line saying how a sign-in went would vanish from the very report
 * meant to explain it. Anything GitHub wrote is passed through here before it is logged or shown.
 */
internal object ReportLogText {
    private val words = Regex("(?i)password|passphrase|psk|token|payload|hex")

    fun safe(text: String): String = words.replace(text, "credential")
}
