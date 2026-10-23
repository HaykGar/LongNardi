package com.haykg.nardi.dev

/**
 * What a dev launch hook asked for. Release builds always get the default (a
 * normal launch): the parser that reads hooks lives only in the debug source set
 * (`src/debug/.../DevHooks.kt`); `src/release` has a stub that ignores the intent.
 */
data class DevLaunch(
    /** Roll these dice on the starting position (white to move). */
    val dice: Pair<Int, Int>? = null,
    /** Draw from black's perspective (the 180° flip). */
    val flipped: Boolean = false,
)
