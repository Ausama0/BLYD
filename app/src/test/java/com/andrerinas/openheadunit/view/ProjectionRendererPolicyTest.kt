package com.andrerinas.openheadunit.view

import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectionRendererPolicyTest {
    @Test fun `verified DiLink uses direct surface output on first install`() {
        assertEquals(0, ProjectionRendererPolicy.resolve(null, "DiLink5.1"))
    }
    @Test fun `unknown devices retain compatible texture default`() {
        assertEquals(1, ProjectionRendererPolicy.resolve(null, "Other"))
        assertEquals(1, ProjectionRendererPolicy.resolve(null, "DiLink6"))
    }
    @Test fun `upgrades preserve every explicitly selected renderer`() {
        for (mode in 0..2) assertEquals(mode, ProjectionRendererPolicy.resolve(mode, "DiLink5.1"))
    }
    @Test fun `invalid imported preferences fall back instead of crashing`() {
        assertEquals(0, ProjectionRendererPolicy.resolve(99, "DiLink5.1"))
        assertEquals(1, ProjectionRendererPolicy.resolve(-1, "Other"))
    }

    // --- the app hotspot's direct display path ---

    private fun forSession(
        stored: Int = 1, appHotspot: Boolean = true, boost: Boolean = true,
        direct: Int = ProjectionRendererPolicy.DIRECT_UNTRIED, softwareYuv: Boolean = false,
    ) = ProjectionRendererPolicy.forSession(stored, appHotspot, boost, direct, softwareYuv)

    @Test fun `an app hotspot session on the default backend is drawn directly`() {
        assertEquals(0, forSession())
        assertEquals(0, forSession(direct = ProjectionRendererPolicy.DIRECT_CONFIRMED))
    }

    @Test fun `the cable and the other wireless routes are drawn as stored`() {
        for (mode in 0..2) assertEquals(mode, forSession(stored = mode, appHotspot = false))
    }

    @Test fun `a backend the user chose is kept on the app hotspot too`() {
        assertEquals(2, forSession(stored = 2))
        assertEquals(0, forSession(stored = 0))
    }

    @Test fun `once the user said it shows nothing the stored backend returns`() {
        assertEquals(1, forSession(direct = ProjectionRendererPolicy.DIRECT_REFUSED))
    }

    @Test fun `the boost switch off and software decoding keep the stored backend`() {
        assertEquals(1, forSession(boost = false))
        assertEquals(1, forSession(softwareYuv = true))
    }

    @Test fun `the question is asked only until it has an answer`() {
        assertEquals(true, ProjectionRendererPolicy.asksAboutDirectPath(true, ProjectionRendererPolicy.DIRECT_UNTRIED))
        assertEquals(false, ProjectionRendererPolicy.asksAboutDirectPath(true, ProjectionRendererPolicy.DIRECT_CONFIRMED))
        assertEquals(false, ProjectionRendererPolicy.asksAboutDirectPath(false, ProjectionRendererPolicy.DIRECT_UNTRIED))
    }

    // A SurfaceView that shows nothing cannot be told from one that shows the picture, so only
    // "Yes" keeps the direct path; silence ends in the backend the car is known to draw with.
    @Test fun `silence is never read as yes and ends in the stored backend`() {
        assertEquals(ProjectionRendererPolicy.DIRECT_UNTRIED, ProjectionRendererPolicy.afterUnanswered(0))
        assertEquals(ProjectionRendererPolicy.DIRECT_UNTRIED, ProjectionRendererPolicy.afterUnanswered(1))
        assertEquals(ProjectionRendererPolicy.DIRECT_REFUSED, ProjectionRendererPolicy.afterUnanswered(2))
        assertEquals(ProjectionRendererPolicy.DIRECT_REFUSED, ProjectionRendererPolicy.afterUnanswered(7))
        for (n in 0..9) assertEquals(false, ProjectionRendererPolicy.afterUnanswered(n) == ProjectionRendererPolicy.DIRECT_CONFIRMED)
    }
}
