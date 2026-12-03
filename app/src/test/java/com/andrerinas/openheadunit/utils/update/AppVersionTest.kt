package com.andrerinas.openheadunit.utils.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    @Test
    fun `tags and version names parse to their numbers`() {
        assertEquals(listOf(1, 0, 4), AppVersion.parse("v1.0.4"))
        assertEquals(listOf(1, 0, 4), AppVersion.parse("1.0.4"))
        assertEquals(listOf(2, 10), AppVersion.parse(" V2.10 "))
        assertEquals(listOf(3), AppVersion.parse("v3"))
    }

    @Test
    fun `a suffix is ignored`() {
        assertEquals(listOf(1, 0, 3), AppVersion.parse("1.0.3-test"))
        assertEquals(listOf(1, 0, 4), AppVersion.parse("v1.0.4-beta.1"))
        assertEquals(listOf(1, 0, 4), AppVersion.parse("1.0.4+build.7"))
    }

    @Test
    fun `text that is not a version gives null`() {
        assertNull(AppVersion.parse(null))
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse("v"))
        assertNull(AppVersion.parse("nightly"))
        assertNull(AppVersion.parse("1..2"))
        assertNull(AppVersion.parse("1.0."))
        assertNull(AppVersion.parse("1.a"))
        assertNull(AppVersion.parse("-test"))
        // Only ASCII digits: Arabic-Indic digits are not a version.
        assertNull(AppVersion.parse("١.٠.٤"))
        // A part too long for an Int.
        assertNull(AppVersion.parse("1234567890.0"))
    }

    @Test
    fun `versions compare number by number, not as text`() {
        assertTrue(AppVersion.compare(listOf(1, 0, 10), listOf(1, 0, 9)) > 0)
        assertTrue(AppVersion.compare(listOf(1, 0, 3), listOf(1, 0, 4)) < 0)
        assertTrue(AppVersion.compare(listOf(2), listOf(1, 9, 9)) > 0)
        assertEquals(0, AppVersion.compare(listOf(1, 1), listOf(1, 1, 0)))
        assertEquals(0, AppVersion.compare(listOf(1, 0, 3), listOf(1, 0, 3)))
    }

    @Test
    fun `a newer tag is offered over the installed version`() {
        assertTrue(AppVersion.isNewer("v1.0.4", "1.0.3"))
        assertTrue(AppVersion.isNewer("v1.0.10", "1.0.9"))
        assertTrue(AppVersion.isNewer("v1.1", "1.0.9"))
    }

    @Test
    fun `the same or an older tag is not offered`() {
        assertFalse(AppVersion.isNewer("v1.0.3", "1.0.3"))
        assertFalse(AppVersion.isNewer("v1.0.3.0", "1.0.3"))
        assertFalse(AppVersion.isNewer("v1.0.2", "1.0.3"))
        assertFalse(AppVersion.isNewer("v1.0.9", "1.0.10"))
    }

    @Test
    fun `a test build compares by its numbers alone`() {
        assertTrue(AppVersion.isNewer("v1.0.4", "1.0.3-test"))
        assertFalse(AppVersion.isNewer("v1.0.3", "1.0.3-test"))
    }

    @Test
    fun `a tag that is not a version is never newer`() {
        assertFalse(AppVersion.isNewer("nightly", "1.0.3"))
        assertFalse(AppVersion.isNewer(null, "1.0.3"))
    }

    @Test
    fun `an unreadable installed version counts as zero`() {
        assertTrue(AppVersion.isNewer("v1.0.0", "unknown"))
        assertTrue(AppVersion.isNewer("v0.0.1", null))
    }

    @Test
    fun `the tag loses only its v`() {
        assertEquals("1.0.4", AppVersion.fromTag("v1.0.4"))
        assertEquals("1.0.4", AppVersion.fromTag("1.0.4"))
        assertEquals("1.0.4-beta", AppVersion.fromTag(" v1.0.4-beta "))
    }
}
