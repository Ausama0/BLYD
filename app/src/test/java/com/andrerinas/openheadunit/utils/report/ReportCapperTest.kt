package com.andrerinas.openheadunit.utils.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportCapperTest {
    private val head = listOf(
        "BLYD 1.0.0 · diagnostic report",
        "Android=10; API=29",
        "--- Wireless setup at report time ---",
        "Mode: native",
        "--- Recent app logs (up to 6000 lines) ---",
    )

    private fun report(logLines: Int, tail: List<String> = emptyList()) =
        (head + (1..logLines).map { "1733140000000 [4] log line $it ".padEnd(100, '.') } + tail).joinToString("\n")

    @Test fun aReportUnderTheLimitIsUntouched() {
        val text = report(10)
        assertSame(text, ReportCapper.cap(text, 1_000_000))
    }

    @Test fun aBigReportKeepsItsHeadAndNewestLinesAndMarksTheCut() {
        val text = report(5000, listOf("--- BYD vehicle interfaces (read-only inventory) ---", "probe: ok"))
        val capped = ReportCapper.cap(text, 50_000)
        assertTrue(ReportCapper.bytes(capped) <= 50_000)
        val lines = capped.split('\n')
        assertEquals(head, lines.subList(0, head.size))
        assertTrue(lines[head.size], lines[head.size].startsWith("[... "))
        // What sits at the end of the report is what was written last; it stays.
        assertEquals("probe: ok", lines.last())
        assertTrue(capped.contains("log line 5000 "))
        assertTrue(!capped.contains("log line 1 "))

        // The marker counts exactly the lines that are gone.
        val total = text.split('\n').size
        val cut = Regex("\\[\\.\\.\\. (\\d+) older").find(capped)!!.groupValues[1].toInt()
        assertEquals(total - (lines.size - 1), cut)
    }

    @Test fun theLimitIsInBytesNotCharacters() {
        // Three bytes per character in UTF-8.
        val text = (head + (1..2000).map { "第$it 行".padEnd(60, '日') }).joinToString("\n")
        val capped = ReportCapper.cap(text, 30_000)
        assertTrue(capped.toByteArray(Charsets.UTF_8).size <= 30_000)
        assertEquals(capped.toByteArray(Charsets.UTF_8).size, ReportCapper.bytes(capped))
        assertTrue(capped.endsWith("第2000 行".padEnd(60, '日')))
    }

    @Test fun aReportWithoutTheLogHeadingIsStillCut() {
        val text = (1..3000).joinToString("\n") { "line $it".padEnd(50, '-') }
        val capped = ReportCapper.cap(text, 20_000)
        assertTrue(ReportCapper.bytes(capped) <= 20_000)
        assertTrue(capped.startsWith("line 1-"))
        assertTrue(capped.endsWith("line 3000".padEnd(50, '-')))
        assertTrue(capped.contains("[... "))
    }

    @Test fun anOversizedHeadCannotCrowdOutTheNewestLines() {
        val bigHead = (1..2000).map { "setup $it".padEnd(100, '=') }
        val text = (bigHead + "--- Recent app logs (up to 6000 lines) ---" + (1..2000).map { "log $it".padEnd(100, '.') })
            .joinToString("\n")
        val capped = ReportCapper.cap(text, 40_000)
        assertTrue(ReportCapper.bytes(capped) <= 40_000)
        assertTrue(capped.startsWith("setup 1="))
        assertTrue(capped.endsWith("log 2000".padEnd(100, '.')))
        assertTrue(capped.split('\n').count { it.startsWith("log ") } > 150)
    }

    @Test fun byteCountingMatchesTheJdk() {
        for (sample in listOf("", "abc", "·", "日本", "emoji 🚗 car", "mixed é 日 🚗")) {
            assertEquals(sample, sample.toByteArray(Charsets.UTF_8).size, ReportCapper.bytes(sample))
        }
    }
}
