package com.andrerinas.openheadunit.view

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SessionProjectionBackendTest {
    private val first = Any()
    private val second = Any()

    @Before fun nothingRaised() = SessionProjectionBackend.resetForTest()
    @After fun nothingLeftBehind() = SessionProjectionBackend.resetForTest()

    @Test fun `a screen on the direct path raises the flag and lowers it when it goes`() {
        assertFalse(SessionProjectionBackend.hotspotDirect)
        SessionProjectionBackend.viewBuilt(first, direct = true)
        assertTrue(SessionProjectionBackend.hotspotDirect)
        SessionProjectionBackend.screenGone(first)
        assertFalse(SessionProjectionBackend.hotspotDirect)
    }

    // The projection screen closed and opened again during a session: Android creates the new one
    // before it destroys the old one.
    @Test fun `an old screen going away does not lower what a newer one raised`() {
        SessionProjectionBackend.viewBuilt(first, direct = true)
        SessionProjectionBackend.viewBuilt(second, direct = true)
        SessionProjectionBackend.screenGone(first)
        assertTrue(SessionProjectionBackend.hotspotDirect)
        SessionProjectionBackend.screenGone(second)
        assertFalse(SessionProjectionBackend.hotspotDirect)
    }

    @Test fun `the newest view decides, also when it is not on the direct path`() {
        SessionProjectionBackend.viewBuilt(first, direct = true)
        SessionProjectionBackend.viewBuilt(second, direct = false)
        assertFalse(SessionProjectionBackend.hotspotDirect)
        // And the same screen rebuilding its view off the path (the question went unanswered).
        SessionProjectionBackend.viewBuilt(first, direct = true)
        SessionProjectionBackend.viewBuilt(first, direct = false)
        assertFalse(SessionProjectionBackend.hotspotDirect)
    }

    @Test fun `a screen that never raised the flag lowers nothing`() {
        SessionProjectionBackend.viewBuilt(first, direct = true)
        SessionProjectionBackend.screenGone(second)
        assertTrue(SessionProjectionBackend.hotspotDirect)
    }
}
