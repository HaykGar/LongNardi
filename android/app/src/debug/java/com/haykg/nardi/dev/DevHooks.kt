package com.haykg.nardi.dev

import android.content.Intent
import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.Opponent

/**
 * Debug-only dev launch hooks (the Android counterpart of the iOS `#if DEBUG`
 * launch arguments). Pass them as one string extra:
 *
 *   adb shell am start -n com.haykg.nardi/.MainActivity --es hooks "'--game-mid 28'"
 *
 * Hooks: `--play-setup`; `--game [--opponent easy|medium|hard] [--first first|second|random]`;
 * `--game-mid N` (a self-played position N turns in, you to roll); `--game-end oin|mars`
 * (one checker from winning); `--pass-and-play` makes `--game` / `--game-mid` a pass &
 * play game; `--settings`; `--tutorial` (the chooser); `--tour [N]` (the quick tour
 * at step N, 0-based); `--history`; `--review [--review-at N]` (the newest saved game's review, scrubbed to
 * position N; combine with `--seed-history` on a fresh install); `--seed-history` (adds a few self-played games to
 * the saved history, with any screen); `--reset-consent-notice` (the first-launch sharing
 * notice shows again; other hooks still win over it). Unknown or malformed hooks are ignored. This file is
 * compiled only into debug builds; `src/release` has a stub with no hook names.
 */
object DevHooks {
    const val EXTRA = "hooks"

    fun fromIntent(intent: Intent?): DevLaunch = parse(intent?.getStringExtra(EXTRA))

    fun parse(args: String?): DevLaunch {
        val tokens = args?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() } ?: return DevLaunch()
        var launch = DevLaunch()
        var i = 0
        while (i < tokens.size) {
            val next = tokens.getOrNull(i + 1)?.lowercase()
            when (tokens[i]) {
                "--play-setup" -> launch = launch.copy(screen = DevScreen.PLAY_SETUP)
                "--game" -> launch = launch.copy(screen = DevScreen.GAME)
                "--pass-and-play" -> launch = launch.copy(mode = GameMode.PASS_AND_PLAY)
                "--settings" -> launch = launch.copy(screen = DevScreen.SETTINGS)
                "--history" -> launch = launch.copy(screen = DevScreen.HISTORY)
                "--review" -> launch = launch.copy(screen = DevScreen.REVIEW)
                "--review-at" -> {
                    next?.toIntOrNull()?.takeIf { it >= 0 }?.let { launch = launch.copy(plies = it) }
                    i++
                }
                "--seed-history" -> launch = launch.copy(seedHistory = true)
                "--reset-consent-notice" -> launch = launch.copy(resetConsent = true)
                "--tutorial" -> launch = launch.copy(screen = DevScreen.TUTORIAL)
                "--tour" -> {
                    val step = next?.toIntOrNull()?.takeIf { it >= 0 }
                    launch = launch.copy(screen = DevScreen.TOUR, plies = step ?: 0)
                    if (step != null) i++
                }
                "--game-mid" -> {
                    next?.toIntOrNull()?.takeIf { it >= 0 }?.let { launch = launch.copy(screen = DevScreen.GAME_MID, plies = it) }
                    i++
                }
                "--game-end" -> {
                    when (next) {
                        "oin" -> launch = launch.copy(screen = DevScreen.GAME_END_OIN)
                        "mars" -> launch = launch.copy(screen = DevScreen.GAME_END_MARS)
                    }
                    i++
                }
                "--opponent" -> {
                    Opponent.entries.firstOrNull { it.name.lowercase() == next }?.let { launch = launch.copy(opponent = it) }
                    i++
                }
                "--first" -> {
                    FirstMove.entries.firstOrNull { it.name.lowercase() == next }?.let { launch = launch.copy(first = it) }
                    i++
                }
            }
            i++
        }
        return launch
    }
}
