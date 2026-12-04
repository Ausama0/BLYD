package com.andrerinas.openheadunit.utils.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.util.TimeZone

class IssueLinkBuilderTest {
    private val issues = "https://github.com/Ausama0/BLYD/issues"
    private val utc = TimeZone.getTimeZone("UTC")

    private fun summary(keyLines: List<String> = emptyList(), gist: String? = null) = IssueLinkBuilder.Summary(
        appVersion = "1.0.0",
        manufacturer = "BYD",
        model = "DiLink 5.0",
        display = "QKQ1.200830.002 release-keys",
        androidRelease = "10",
        sdk = 29,
        steps = listOf("listening" to "ok", "network_ready" to "ok", "phone_answered" to "ok",
            "phone_joined" to "failed", "connected" to "pending"),
        problems = listOf("phone_join_failed"),
        keyLines = keyLines,
        gistUrl = gist,
    )

    /** The query parameters of [url], decoded as GitHub reads them. */
    private fun params(url: String): Map<String, String> {
        val query = url.substringAfter('?')
        return query.split('&').associate {
            val (k, v) = it.split('=', limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }
    }

    @Test fun theFormIsTheIssuesPageWithNew() {
        assertEquals("https://github.com/Ausama0/BLYD/issues/new", IssueLinkBuilder.newIssueUrl(issues))
        assertEquals("https://github.com/Ausama0/BLYD/issues/new", IssueLinkBuilder.newIssueUrl("$issues/ "))
        assertTrue(IssueLinkBuilder.build(issues, summary()).startsWith("https://github.com/Ausama0/BLYD/issues/new?title="))
    }

    @Test fun aShortSummaryCarriesEverySectionInOrder() {
        val url = IssueLinkBuilder.build(issues, summary(listOf("10:00:01 SoftApCredentials: BSSID source: sysfs"), "https://gist.github.com/abc"))
        assertTrue(url.length <= IssueLinkBuilder.MAX_URL_LENGTH)
        val p = params(url)
        assertEquals("Diagnostic report: BYD DiLink 5.0 (BLYD 1.0.0)", p["title"])
        assertEquals("""
            Full report: https://gist.github.com/abc

            **BLYD** 1.0.0
            Head unit: BYD DiLink 5.0
            Build: QKQ1.200830.002 release-keys
            Android 10 (API 29)

            **Wireless checklist**
            Steps: listening=ok, network_ready=ok, phone_answered=ok, phone_joined=failed, connected=pending
            Problems: phone_join_failed

            **Key log lines**
            ```
            10:00:01 SoftApCredentials: BSSID source: sysfs
            ```

            **What happened?**

        """.trimIndent(), p["body"])
    }

    @Test fun withoutAnUploadTheSummaryStartsWithTheUnit() {
        val body = params(IssueLinkBuilder.build(issues, summary()))["body"]!!
        assertTrue(body, body.startsWith("**BLYD** 1.0.0\n"))
        assertTrue(body.contains("Problems: phone_join_failed"))
        assertFalse(body.contains("Key log lines"))
    }

    @Test fun textIsEncodedSoNothingBreaksTheQuery() {
        val tricky = "a&b=c#d?e+f %20 é 日"
        val url = IssueLinkBuilder.build(issues, summary(listOf(tricky)))
        // Only the two parameters' own separators survive unencoded.
        assertEquals(1, url.count { it == '?' })
        assertEquals(1, url.count { it == '&' })
        assertFalse(url.contains('#'))
        assertFalse(url.contains(' '))
        assertFalse(url.contains('\n'))
        assertTrue(url.contains("%0A"))
        assertTrue(url.contains("Head+unit"))
        assertTrue(params(url)["body"]!!.contains(tricky))
    }

    @Test fun manyLogLinesStayUnderTheLimitAndKeepTheNewest() {
        val lines = (1..12).map { "10:00:$it NativeAA: Attempt summary #$it ".padEnd(178, 'x') }
        val url = IssueLinkBuilder.build(issues, summary(lines, "https://gist.github.com/someone/0123456789abcdef0123456789abcdef"))
        assertTrue(url.length.toString(), url.length <= IssueLinkBuilder.MAX_URL_LENGTH)
        val body = params(url)["body"]!!
        // Higher priorities are all there.
        assertTrue(body.startsWith("Full report: https://gist.github.com/someone/"))
        assertTrue(body.contains("**BLYD** 1.0.0"))
        assertTrue(body.contains("**Wireless checklist**"))
        // The newest line made it; the oldest did not; what is kept reads oldest first.
        assertTrue(body.contains("Attempt summary #12 "))
        assertFalse(body.contains("Attempt summary #1 "))
        val kept = Regex("Attempt summary #(\\d+)").findAll(body).map { it.groupValues[1].toInt() }.toList()
        // A run of the newest lines, oldest first, ending with the newest.
        assertEquals((kept.first()..12).toList(), kept)
        assertTrue(kept.size in 1 until lines.size)
    }

    @Test fun lowerPrioritiesGoFirstWhenSpaceIsShort() {
        val gist = "https://gist.github.com/abc"
        val full = params(IssueLinkBuilder.build(issues, summary(gist = gist), maxLength = 10_000))["body"]!!
        val gistAndUnit = full.substringBefore("\n\n**Wireless checklist**")
        // Exactly the room for the upload link and the unit details, and not one character more.
        val limit = "$issues/new?title=".length + IssueLinkBuilder.encode(IssueLinkBuilder.title(summary())).length +
            "&body=".length + IssueLinkBuilder.encode(gistAndUnit).length
        val url = IssueLinkBuilder.build(issues, summary(listOf("10:00:00 Handshake failed"), gist), maxLength = limit)
        assertEquals(limit, url.length)
        assertEquals(gistAndUnit, params(url)["body"])
        assertTrue(gistAndUnit.startsWith("Full report: $gist\n\n**BLYD** 1.0.0"))
    }

    @Test fun aTinyLimitStillGivesAWorkingLink() {
        val url = IssueLinkBuilder.build(issues, summary(listOf("x Handshake failed")), maxLength = 80)
        assertTrue(url, url.length <= 80)
        assertTrue(url.startsWith("https://github.com/Ausama0/BLYD/issues/new?title="))
        assertNull(params(url)["body"])
    }

    @Test fun keyLinesAreTheNewestMatchesShortened() {
        val report = listOf(
            "BLYD 1.0.0 · diagnostic report",
            "1796220180000 [4] [12] NativeAA: Attempt summary: bt=ok wifi=failed",
            "1796220181000 [4] unrelated line",
            "1796220182000 [5] [33] AapTransport: Handshake failed",
            "1796220183000 [4] SoftApCredentials: No interface looks like an access point; waiting for one.",
            "1796220184000 [5] [7] AapService: credential refresh abandoned - the manager was stopped",
            "1796220185000 [4] SoftApCredentials: BSSID source: sysfs",
            "1796220186000 [4] [1] NativeAA: attempt SUMMARY: second",
            "[99] Handshake failed on accessory device X",
            "1796220187000 [4] " + "NativeAA: Attempt summary ".padEnd(400, 'z'),
            // One more than the limit holds, so the oldest match is the one dropped.
        ).let { listOf(it[0], "1796220179000 [4] NativeAA: Attempt summary: oldest") + it.drop(1) }.joinToString("\n")
        val lines = IssueLinkBuilder.keyLines(report, utc)
        assertEquals(IssueLinkBuilder.MAX_KEY_LINES, lines.size)
        assertEquals(listOf(
            "14:03:00 NativeAA: Attempt summary: bt=ok wifi=failed",
            "14:03:02 AapTransport: Handshake failed",
            "14:03:03 SoftApCredentials: No interface looks like an access point; waiting for one.",
            "14:03:04 AapService: credential refresh abandoned - the manager was stopped",
            "14:03:05 SoftApCredentials: BSSID source: sysfs",
            "14:03:06 NativeAA: attempt SUMMARY: second",
            "Handshake failed on accessory device X",
        ), lines.dropLast(1))
        assertEquals(IssueLinkBuilder.MAX_KEY_LINE_CHARS, lines.last().length)
        assertTrue(lines.last().startsWith("14:03:07 NativeAA: Attempt summary"))
        assertTrue(lines.last().endsWith("..."))
    }

    @Test fun aFullWorstCaseSummaryFitsTheQrLimit() {
        val report = (1..6000).joinToString("\n") { "1796220180000 [4] NativeAA: Attempt summary $it ".padEnd(990, '#') }
        val url = IssueLinkBuilder.build(issues, summary(IssueLinkBuilder.keyLines(report, utc), "https://gist.github.com/u/" + "f".repeat(32)))
        assertTrue(url.length <= IssueLinkBuilder.MAX_URL_LENGTH)
        assertTrue(params(url)["body"]!!.contains("Attempt summary 6000"))
    }
}
