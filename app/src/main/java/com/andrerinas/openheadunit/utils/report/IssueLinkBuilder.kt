package com.andrerinas.openheadunit.utils.report

import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A prefilled "new issue" link short enough for a QR code a phone can read off a car screen.
 *
 * The car may have no internet at all, but the phone in the driver's hand has. The link opens
 * GitHub's issue form with a compact summary already in it: who sent it from what, the wireless
 * checklist, and the few log lines that most often say where a connection stopped. Sections are
 * added in priority order for as long as the whole encoded link stays within [MAX_URL_LENGTH].
 */
object IssueLinkBuilder {
    /** What a QR code on a car screen can still be scanned with. */
    const val MAX_URL_LENGTH = 1800

    /** Log lines worth the space, in no particular order. */
    val KEY_LOG_MARKERS = listOf(
        "Attempt summary",
        "Session summary",
        "Handshake failed",
        "No interface looks like",
        "credential refresh abandoned",
        "BSSID source",
    )

    const val MAX_KEY_LINES = 8
    const val MAX_KEY_LINE_CHARS = 220
    private const val MAX_TITLE_CHARS = 90

    data class Summary(
        val appVersion: String,
        val manufacturer: String,
        val model: String,
        val display: String,
        val androidRelease: String,
        val sdk: Int,
        /** Checklist steps in order, as name to state. */
        val steps: List<Pair<String, String>>,
        val problems: List<String>,
        /** Key log lines, oldest first. */
        val keyLines: List<String>,
        /** The uploaded report, when there is one; it goes first. */
        val gistUrl: String? = null,
    )

    /** "https://github.com/owner/repo/issues" (the github_issues_url string) to its new-issue form. */
    fun newIssueUrl(issuesUrl: String) = issuesUrl.trim().trimEnd('/') + "/new"

    fun title(summary: Summary) =
        "Diagnostic report: ${summary.manufacturer.trim()} ${summary.model.trim()} (BLYD ${summary.appVersion})"
            .replace(Regex("\\s+"), " ").take(MAX_TITLE_CHARS)

    /**
     * The last [MAX_KEY_LINES] lines of [report] naming one of [KEY_LOG_MARKERS], oldest first, each
     * shortened: a journal line's epoch prefix becomes the local time, and the thread number goes.
     */
    fun keyLines(report: String, zone: TimeZone = TimeZone.getDefault()): List<String> {
        val found = ArrayList<String>()
        for (line in report.lineSequence()) {
            if (KEY_LOG_MARKERS.any { line.contains(it, ignoreCase = true) }) {
                found.add(compact(line, zone))
                if (found.size > MAX_KEY_LINES) found.removeAt(0)
            }
        }
        return found
    }

    private val journalLine = Regex("^(\\d{12,14}) \\[\\d] (?:\\[\\d+] )?(.*)$")
    private val threadPrefix = Regex("^\\[\\d+] ")

    internal fun compact(line: String, zone: TimeZone): String {
        val match = journalLine.find(line.trim())
        val text = if (match != null) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = zone }
                .format(Date(match.groupValues[1].toLong()))
            "$time ${match.groupValues[2]}"
        } else line.trim().replace(threadPrefix, "")
        return if (text.length <= MAX_KEY_LINE_CHARS) text else text.take(MAX_KEY_LINE_CHARS - 3) + "..."
    }

    fun build(issuesUrl: String, summary: Summary, maxLength: Int = MAX_URL_LENGTH): String {
        val base = newIssueUrl(issuesUrl)
        var title = title(summary)
        fun url(body: String) = "$base?title=${encode(title)}" + if (body.isEmpty()) "" else "&body=${encode(body)}"
        while (title.isNotEmpty() && url("").length > maxLength) title = title.dropLast(1)

        val gist = summary.gistUrl?.let { "Full report: $it" }
        val device = listOf(
            "**BLYD** ${summary.appVersion}",
            "Head unit: ${summary.manufacturer} ${summary.model}".trim(),
            "Build: ${summary.display}",
            "Android ${summary.androidRelease} (API ${summary.sdk})",
        ).joinToString("\n")
        val checklist = listOf(
            "**Wireless checklist**",
            "Steps: " + summary.steps.joinToString(", ") { (step, state) -> "$step=$state" },
            "Problems: " + summary.problems.joinToString(", ").ifEmpty { "none" },
        ).joinToString("\n")
        val prompt = "**What happened?**\n"

        // Display order, top to bottom. Each is filled in priority order below.
        var showGist: String? = null
        var showDevice: String? = null
        var showChecklist: String? = null
        val showLines = ArrayList<String>()
        var showPrompt: String? = null
        fun body(): String {
            val logs = if (showLines.isEmpty()) null
                else "**Key log lines**\n```\n" + showLines.joinToString("\n") + "\n```"
            return listOfNotNull(showGist, showDevice, showChecklist, logs, showPrompt).joinToString("\n\n")
        }
        fun fits() = url(body()).length <= maxLength

        if (gist != null) { showGist = gist; if (!fits()) showGist = null }
        showDevice = device; if (!fits()) showDevice = null
        showChecklist = checklist; if (!fits()) showChecklist = null
        // Newest first: when space runs out, the oldest lines are the ones left out.
        for (line in summary.keyLines.asReversed()) {
            showLines.add(0, line)
            if (!fits()) { showLines.removeAt(0); break }
        }
        showPrompt = prompt; if (!fits()) showPrompt = null
        return url(body())
    }

    /** Form encoding: GitHub reads "+" as a space in these links, which keeps them short. */
    fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")
}
