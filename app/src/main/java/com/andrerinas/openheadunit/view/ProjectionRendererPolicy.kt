package com.andrerinas.openheadunit.view

/** Preserve explicit choices. Only the verified DiLink 5.1 gets direct surface output by default. */
object ProjectionRendererPolicy {
    const val SURFACE = 0
    const val TEXTURE = 1

    fun resolve(storedMode: Int?, model: String): Int {
        if (storedMode in 0..2) return storedMode!!
        return if (model.equals("DiLink5.1", ignoreCase = true)) 0 else 1
    }

    // --- the app hotspot's direct display path (BLYD 1.0.7) ---------------------------------------
    //
    // On a Seal 6 over the app hotspot (1.0.5) the decoder released 149-151 frames in every 5 s
    // window and TextureView put 123-142 of them on the glass: a frame that arrives within the same
    // refresh as the one before replaces it, and a 2.4 GHz link delivers frames in exactly such
    // pairs. SurfaceView is handed frames timed one refresh apart (FrameReleasePacer) and shows
    // each of them, a refresh sooner. So a session over the app hotspot is drawn through
    // SurfaceView, unless the user chose a backend other than the default TextureView, the user
    // said the direct path shows nothing, or the picture is decoded in software into the GL view.
    // The stored choice is never written, so a cable session is drawn exactly as before.

    /** What the user has said about the direct path so far (Settings.hotspotDirectDisplay). */
    const val DIRECT_UNTRIED = 0
    const val DIRECT_CONFIRMED = 1
    const val DIRECT_REFUSED = 2

    /** Sessions the question may go unanswered before the direct path is given up for good. */
    const val UNANSWERED_BEFORE_GIVING_UP = 3

    fun usesDirectPath(
        storedMode: Int,
        appHotspotSession: Boolean,
        boost: Boolean,
        direct: Int,
        softwareYuv: Boolean,
    ): Boolean = appHotspotSession && boost && storedMode == TEXTURE && direct != DIRECT_REFUSED && !softwareYuv

    /** The backend for one session: [storedMode] unless the app hotspot's direct path applies. */
    fun forSession(
        storedMode: Int,
        appHotspotSession: Boolean,
        boost: Boolean,
        direct: Int,
        softwareYuv: Boolean,
    ): Int = if (usesDirectPath(storedMode, appHotspotSession, boost, direct, softwareYuv)) SURFACE else storedMode

    /** Whether the "Do you see the screen?" question is put to the user on this session. */
    fun asksAboutDirectPath(usesDirectPath: Boolean, direct: Int): Boolean =
        usesDirectPath && direct == DIRECT_UNTRIED

    /**
     * The state after a session whose question got no answer. Silence is never read as "it works":
     * a SurfaceView that shows nothing looks to the app exactly like one that shows the picture
     * (issue #767), and TextureView is the backend this car is known to draw with. So a session
     * that leaves the question alone goes back to the stored backend for the rest of it, and after
     * [UNANSWERED_BEFORE_GIVING_UP] such sessions the direct path is given up, as if the user had
     * pressed "Switch renderer". Only "Yes" keeps it.
     */
    fun afterUnanswered(unansweredBefore: Int): Int =
        if (unansweredBefore + 1 >= UNANSWERED_BEFORE_GIVING_UP) DIRECT_REFUSED else DIRECT_UNTRIED

    /** How long the question stays up before the session goes back to the stored backend. */
    const val QUESTION_STAYS_MS = 30_000L
}
