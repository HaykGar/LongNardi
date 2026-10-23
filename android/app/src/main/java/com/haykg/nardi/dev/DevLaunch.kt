package com.haykg.nardi.dev

import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.Opponent

/** Where a dev launch hook jumps to. */
enum class DevScreen {
    PLAY_SETUP,
    /** A new game (see [DevLaunch.opponent], [DevLaunch.first]). */
    GAME,
    /** A self-played position [DevLaunch.plies] turns in, White (you) to roll. */
    GAME_MID,
    /** One checker from the end, so the game-over screen shows: an oin or a mars win. */
    GAME_END_OIN,
    GAME_END_MARS,
    /** Global Settings (board theme). */
    SETTINGS,
    /** The tutorial chooser. */
    TUTORIAL,
    /** The quick tour, opened at step [DevLaunch.plies] (0-based). */
    TOUR,
    /** The saved-games list. */
    HISTORY,
    /** The newest saved game's review, the scrubber at [DevLaunch.plies]. */
    REVIEW,
}

/**
 * What a dev launch hook asked for. Release builds always get the default (a
 * normal launch): the parser that reads hooks lives only in the debug source set
 * (`src/debug/.../DevHooks.kt`); `src/release` has a stub that ignores the intent.
 */
data class DevLaunch(
    val screen: DevScreen? = null,
    val plies: Int = 0,
    val opponent: Opponent? = null,
    val first: FirstMove? = null,
    /** Null = vs Computer. */
    val mode: GameMode? = null,
    /** Add a few self-played games to the saved history first. */
    val seedHistory: Boolean = false,
    /** Bring back the one-time sharing notice (iOS `--reset-consent-notice`). */
    val resetConsent: Boolean = false,
)
