package com.haykg.nardi.dev

import android.content.Intent
import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.Opponent
import com.haykg.nardi.review.ReviewState
import com.haykg.nardi.ui.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
 * notice shows again; other hooks still win over it); `--analyzer` (the position editor on the
 * standard start); `--analyzer-run` (analysis of the standard start); `--analyzer-mid N` (analysis of
 * a self-played position N turns in, 6-3 to play); `--review-analyzer [--review-at N]` (the newest
 * saved game's review opened in the analyzer from position N, game dice on); `--analyzer-pos
 * <24 comma-separated cells> <side 0|1> <d1> <d2>` (analysis of any position). Unknown or malformed hooks are ignored. This file is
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
                "--analyzer" -> launch = launch.copy(screen = DevScreen.ANALYZER)
                "--analyzer-run" -> launch = launch.copy(screen = DevScreen.ANALYZER_RUN)
                "--analyzer-mid" -> {
                    next?.toIntOrNull()?.takeIf { it >= 0 }?.let { launch = launch.copy(screen = DevScreen.ANALYZER_MID, plies = it) }
                    i++
                }
                "--review-analyzer" -> launch = launch.copy(screen = DevScreen.REVIEW_ANALYZER)
                "--analyzer-pos" -> {
                    val cells = tokens.getOrNull(i + 1)?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
                    val side = tokens.getOrNull(i + 2)?.toIntOrNull()
                    val d = listOfNotNull(tokens.getOrNull(i + 3)?.toIntOrNull(), tokens.getOrNull(i + 4)?.toIntOrNull())
                    if (cells?.size == 24 && side in 0..1 && d.size == 2 && d.all { it in 1..6 }) {
                        launch = launch.copy(screen = DevScreen.ANALYZER_POS, board = cells, side = side!!, dice = d)
                    }
                    i += 4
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

    /** Carry out [l] on the app (a normal launch does nothing). Debug builds only. */
    fun apply(l: DevLaunch, host: DevHost) = with(host) {
        // Seeding suspends (self-play), so a review hook opens from the same coroutine, after it.
        val reviewHook = l.screen == DevScreen.REVIEW || l.screen == DevScreen.REVIEW_ANALYZER
        if (l.seedHistory || reviewHook) scope.launch(storeDispatcher) {
            if (l.seedHistory) DevPositions.seedGames(System.currentTimeMillis()).forEach(history::add)
            if (reviewHook) {
                history.load()
                val newest = history.games.value.firstOrNull()
                withContext(Dispatchers.Main) { if (newest != null) openReview(newest) else go(Route.HISTORY) }
                if (newest != null && l.screen == DevScreen.REVIEW_ANALYZER) {
                    review.state.first { it is ReviewState.Ready }
                    withContext(Dispatchers.Main) { openReviewInAnalyzer(l.plies) }
                }
            }
        }
        val mode = l.mode ?: GameMode.VS_COMPUTER
        when (l.screen) {
            DevScreen.HISTORY -> go(Route.HISTORY)
            DevScreen.REVIEW, DevScreen.REVIEW_ANALYZER -> setReviewStart(l.plies) // opened above, after any seeding
            DevScreen.ANALYZER -> { edit { standardStart() }; openAnalyzer() }
            DevScreen.ANALYZER_RUN -> { edit { standardStart() }; openAnalyzer(); startAnalysis() }
            DevScreen.ANALYZER_POS -> {
                edit { copy(board = l.board!!.toIntArray(), sideToMove = l.side) }
                openAnalyzer()
                startAnalysis(l.dice!!.toIntArray())
            }
            DevScreen.ANALYZER_MID -> {
                openAnalyzer()
                scope.launch {
                    val board = DevPositions.selfPlayBoard(l.plies)
                    edit { copy(board = board, sideToMove = 0) }
                    startAnalysis(intArrayOf(6, 3))
                }
            }
            null -> Unit
            DevScreen.PLAY_SETUP -> go(Route.PLAY_SETUP)
            DevScreen.SETTINGS -> go(Route.SETTINGS)
            DevScreen.TUTORIAL -> go(Route.TUTORIAL_CHOOSER)
            DevScreen.TOUR -> openTour(l.plies)
            DevScreen.GAME -> {
                session.newGame(l.opponent ?: config.opponent, l.first ?: config.first, mode)
                go(Route.GAME)
            }
            DevScreen.GAME_MID -> {
                go(Route.GAME)
                scope.launch {
                    session.startFromPosition(DevPositions.selfPlayBoard(l.plies), l.opponent ?: Opponent.MEDIUM, mode)
                }
            }
            DevScreen.GAME_END_OIN, DevScreen.GAME_END_MARS -> {
                go(Route.GAME)
                session.startFromPosition(DevPositions.oneFromTheEnd(l.screen == DevScreen.GAME_END_MARS),
                    l.opponent ?: Opponent.EASY, mode)
            }
        }
    }
}
