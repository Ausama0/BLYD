package com.andrerinas.openheadunit.utils

import kotlin.math.roundToInt

/**
 * Keeps Android Auto's layout when the link forces a smaller picture than the panel would get.
 *
 * Android Auto chooses its layout (two apps side by side, or one app with large icons) from the
 * screen size in dp, which is pixels / (dpi / 160). Lowering the pixels alone therefore shrinks
 * the screen it thinks it has. Lowering the density by the same factor keeps the dp size, so the
 * capped picture shows the same layout, only with fewer pixels.
 */
object LinkDensityPolicy {
    /** Lowest density sent, so a very small cap never asks for an unreadably dense layout. */
    const val MIN_DPI = 80

    /** The shrink from [fromW] x [fromH] to [toW] x [toH], at most 1. */
    fun scale(fromW: Int, fromH: Int, toW: Int, toH: Int): Float {
        if (fromW <= 0 || fromH <= 0 || toW <= 0 || toH <= 0) return 1f
        return minOf(1f, toW.toFloat() / fromW, toH.toFloat() / fromH)
    }

    fun scaledDpi(dpi: Int, scale: Float): Int =
        if (scale >= 0.999f) dpi else (dpi * scale).roundToInt().coerceAtLeast(MIN_DPI)
}
