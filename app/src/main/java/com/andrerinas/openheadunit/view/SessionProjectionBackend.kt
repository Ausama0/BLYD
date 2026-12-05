package com.andrerinas.openheadunit.view

/**
 * What the projection screen is actually drawing the session in progress through, where that is
 * not the stored choice: the app hotspot's direct path (ProjectionRendererPolicy.forSession).
 *
 * The decoder of the main picture paces its frames for SurfaceView and for nothing else, and until
 * 1.0.7 it read the stored choice to know. AapProjectionActivity says so whenever it builds its
 * view, before the decoder is given the surface.
 *
 * The flag belongs to the screen that raised it. When the projection screen is closed and opened
 * again during a session, Android creates the new one before it destroys the old one, and the old
 * one's goodbye must not lower what the new one has just raised.
 */
object SessionProjectionBackend {
    /** The screen whose view is on the direct path; null when the picture is not drawn through it. */
    @Volatile private var directScreen: Any? = null

    /** Whether the main picture is being drawn through the app hotspot's direct path. */
    val hotspotDirect: Boolean get() = directScreen != null

    /** [screen] has built its view, on the direct path or not. The newest view is the one drawn to. */
    fun viewBuilt(screen: Any, direct: Boolean) {
        directScreen = if (direct) screen else null
    }

    /** [screen] is going away. What a newer screen has said stands. */
    fun screenGone(screen: Any) {
        if (directScreen === screen) directScreen = null
    }

    internal fun resetForTest() {
        directScreen = null
    }
}
