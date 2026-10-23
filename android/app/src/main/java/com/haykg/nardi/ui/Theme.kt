package com.haykg.nardi.ui

import androidx.compose.ui.graphics.Color

/**
 * Theme tokens copied verbatim from iOS `Theme.swift` (`Palette`, `RadialSurface`).
 * iOS is the source of truth; change a colour there first, then here.
 */
object Palette {
    val cream = Color(0xFFF3E6CD)
    val creamDim = Color(0xFFC9B898)

    // Board (wood)
    val woodFrameTop = Color(0xFF7D4527)
    val woodFrameBottom = Color(0xFF582D16)
    val leafTop = Color(0xFF8A5330)
    val leafBottom = Color(0xFF6B3D20)
    val centerBarTop = Color(0xFF4A2814)
    val centerBarBottom = Color(0xFF341D0D)
    val trayTop = Color(0xFF5C1616)
    val trayBottom = Color(0xFF380C0C)
    val pipBadgeTop = Color(0xFFDCC69D)
    val pipBadgeBottom = Color(0xFFB89A63)
    val pipBadgeInk = Color(0xFF3A2410)
    val gutterPinTop = Color(0xFFE6C46A)
    val gutterPinBottom = Color(0xFFA97F28)

    // Triangle points (alternate cream/dark per column parity)
    val pointCream = Color(0xFFE8D1A2)
    val pointDark = Color(0xFF66391D)

    // Checkers: radial stops (0, 0.66, 1)
    val whiteCheckerStops = listOf(Color(0xFFFDF6E4), Color(0xFFEAD7AB), Color(0xFFD6BD88))
    val blackCheckerStops = listOf(Color(0xFF4C3726), Color(0xFF241812), Color(0xFF120B06))
    val whiteCheckerRing = Color(0xFF5B3D1C)
    val whiteCheckerInner = Color(0x6678562A)
    val whiteCheckerCountInk = Color(0xFF5B3F1E)
    val blackCheckerRing = Color(0xFFC99A45)
    val blackCheckerInner = Color(0x80C99A45)
    val blackCheckerCountInk = Color(0xFFF2E6C8)

    // Board affordances
    val startDotStops = listOf(Color(0xFF9CF5A6), Color(0xFF3AA84E))
}

/** Full-bleed radial screen surface (iOS `RadialSurface`). */
data class RadialSurface(
    val inner: Color,
    val outer: Color,
    val centerX: Float,
    val centerY: Float,
    val radiusFactor: Float,
) {
    companion object {
        val feltGreen = RadialSurface(Color(0xFF356451), Color(0xFF173026), 0.50f, 0.40f, 0.90f)
    }
}
