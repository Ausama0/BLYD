package com.andrerinas.openheadunit.hud

/**
 * The layout of the dashboard's test picture ([ClusterTestPicture]), kept apart from its window so
 * that it can be checked without a screen.
 */
internal object ClusterTestCard {

    /** A rectangle as fractions of the card. */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** The middle of the card, for a side window and for a safe area too small to write in. */
    val MIDDLE = Box(0.08f, 0.25f, 0.92f, 0.75f)

    private const val SMALLEST_SPAN = 0.15f

    /**
     * Where the card's framed block goes. Across a whole layer it is the safe area the phone is
     * told to keep the car in ([ClusterMapConfig.Profile.contentInsets]), so the name sits where
     * the route would. A side window is cut around that same area, so there it is the middle of
     * the window.
     */
    fun block(profile: ClusterMapConfig.Profile, sideWindow: Boolean): Box {
        if (sideWindow) return MIDDLE
        val width = profile.contentWidth.toFloat()
        val height = profile.contentHeight.toFloat()
        if (width <= 0f || height <= 0f) return MIDDLE
        val insets = profile.contentInsets
        val box = Box(insets.left / width, insets.top / height, 1f - insets.right / width, 1f - insets.bottom / height)
        val usable = box.right - box.left >= SMALLEST_SPAN && box.bottom - box.top >= SMALLEST_SPAN
        return if (usable) box else MIDDLE
    }
}
