package com.andrerinas.openheadunit.utils.report

/**
 * Fits a diagnostic report under an upload limit without losing what gets read first.
 *
 * A report is a short header and setup snapshot, then up to 6000 log lines, oldest first, and
 * sometimes a vehicle inventory at the very end. When it is too big, the head (everything up to the
 * "Recent app logs" heading) and the newest lines are kept, and one line marks what was cut.
 */
object ReportCapper {
    /** The heading DiagnosticReport writes before the log lines. */
    const val LOG_SECTION = "--- Recent app logs"

    /** The head never takes more than this share of the limit, so recent lines always fit. */
    private const val HEAD_SHARE = 2

    /** Room kept for the marker line. */
    private const val MARKER_ROOM = 160

    fun marker(cutLines: Int) =
        "[... $cutLines older log lines cut here so the report fits the upload limit; the newest lines follow ...]"

    fun cap(report: String, maxBytes: Int): String {
        if (bytes(report) <= maxBytes) return report
        val lines = report.split('\n')
        val logHeading = lines.indexOfFirst { it.startsWith(LOG_SECTION) }

        // The head: up to the log heading, or a quarter of the limit when there is no heading.
        val headLimit = if (logHeading >= 0) maxBytes / HEAD_SHARE else maxBytes / 4
        val headEnd = if (logHeading >= 0) logHeading + 1 else lines.size
        var headCount = 0
        var used = 0
        while (headCount < headEnd) {
            val size = bytes(lines[headCount]) + 1
            if (used + size > headLimit) break
            used += size
            headCount++
        }

        // The tail: newest lines first, for as long as they fit.
        val budget = maxBytes - used - MARKER_ROOM
        var tailCount = 0
        var tailUsed = 0
        while (headCount + tailCount < lines.size) {
            val size = bytes(lines[lines.size - 1 - tailCount]) + 1
            if (tailUsed + size > budget) break
            tailUsed += size
            tailCount++
        }

        val cut = lines.size - headCount - tailCount
        val kept = lines.subList(0, headCount) + marker(cut) + lines.subList(lines.size - tailCount, lines.size)
        return kept.joinToString("\n")
    }

    internal fun bytes(text: String): Int {
        var total = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            total += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return total
    }
}
