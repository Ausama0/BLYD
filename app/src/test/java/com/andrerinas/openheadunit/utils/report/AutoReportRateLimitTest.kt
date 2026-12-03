package com.andrerinas.openheadunit.utils.report

import com.andrerinas.openheadunit.utils.report.AutoReportRateLimit.allows
import com.andrerinas.openheadunit.utils.report.AutoReportRateLimit.record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.TimeZone

class AutoReportRateLimitTest {
    private val now = 1_796_292_180_000L // 2026-12-03 10:03 UTC
    private val minute = 60_000L
    private val hour = 60 * minute

    @Test fun theFirstReportIsAllowed() {
        assertTrue(allows(emptyList(), now))
    }

    @Test fun atMostOneReportEveryFifteenMinutes() {
        assertFalse(allows(listOf(now), now))
        assertFalse(allows(listOf(now - 14 * minute), now))
        assertTrue(allows(listOf(now - 15 * minute), now))
    }

    @Test fun atMostSixReportsInADay() {
        val six = (1..6).map { now - it * 3 * hour } // 3 to 18 hours ago
        assertFalse(allows(six, now))
        assertTrue(allows(six.drop(1), now))
        // The oldest is a full day old, so it no longer counts.
        assertTrue(allows(six.dropLast(1) + (now - 24 * hour), now))
    }

    @Test fun recordingKeepsOnlyTheLastDay() {
        assertEquals(listOf(now), record(emptyList(), now))
        assertEquals(listOf(now - 2 * hour, now), record(listOf(now - 25 * hour, now - 2 * hour), now))
        val many = (1..10).map { now - it * hour }
        val kept = record(many, now)
        assertEquals(6, kept.size)
        assertEquals(now, kept.last())
    }

    @Test fun aClockThatWentBackDoesNotBlockReports() {
        assertTrue(allows(listOf(now + 2 * hour), now))
        assertEquals(listOf(now), record(listOf(now + 2 * hour), now))
    }

    @Test fun theDescriptionNamesTheTimeTheFailureAndTheModel() {
        assertEquals(
            "BLYD automatic report 2026-12-03 10:03 PHONE_JOIN_FAILED DiLink 5.0",
            AutoReportPolicy.description(Date(now), "PHONE_JOIN_FAILED", " DiLink 5.0 ", TimeZone.getTimeZone("UTC")),
        )
    }
}
