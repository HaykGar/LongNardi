package com.haykg.nardi.tutorial

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The control a quick-tour step rings with the coach-mark glow (iOS `TutorialContent.Target`). */
@Serializable
enum class TourTarget {
    @SerialName("board") BOARD,
    @SerialName("dice") DICE,
    @SerialName("confirm") CONFIRM,
    @SerialName("undo") UNDO,
    @SerialName("replay") REPLAY,
    @SerialName("settings") SETTINGS,
    @SerialName("resign") RESIGN,
}

/**
 * The tutorial's text, steps and board position, decoded from the shared data file
 * `shared/tutorial/tutorial.json` (packaged as the asset `tutorial/tutorial.json`;
 * iOS bundles the same file). The screens only lay it out; nothing a player reads
 * in the tutorial lives in Kotlin.
 */
@Serializable
data class TutorialContent(val chooser: Chooser, val quickTour: QuickTour) {
    @Serializable
    data class Chooser(val title: String, val intro: String, val back: String, val quickTour: Card, val fullLesson: Card)

    @Serializable
    data class Card(val title: String, val subtitle: String, val badge: String? = null)

    @Serializable
    data class QuickTour(
        val title: String,
        /** "FAST TOUR" in "FAST TOUR · 1 / 7". */
        val stepLabel: String,
        /** Shown when the tutorial game ends and resets. */
        val restartNotice: String,
        val labels: Labels,
        val position: Position,
        /** Once parsed: only the ones for this app. */
        val steps: List<Step>,
    )

    /** The tour's own controls and its illustrative settings / resign menus. */
    @Serializable
    data class Labels(
        val skip: String,
        val back: String,
        val next: String,
        val startPlaying: String,
        val restart: String,
        val animationSpeed: String,
        val quit: String,
        val resignHeading: String,
        val resignSingle: String,
        val resignMars: String,
    )

    /** The apps a step can be limited to, for a control only one of them has. */
    @Serializable
    enum class Platform {
        @SerialName("ios") IOS,
        @SerialName("android") ANDROID,
    }

    @Serializable
    data class Step(
        val target: TourTarget,
        val title: String,
        val body: String,
        /** Null = every app. */
        val platforms: List<Platform>? = null,
    )

    /**
     * A board in `nardi_set_position` cell order (2 rows x 12, row-major): 24 signed
     * counts, positive for white, negative for black.
     */
    @Serializable
    class Position(val board: IntArray, val sideToMove: String) {
        /** The engine's side number: 0 = white, 1 = black. */
        val side: Int get() = if (sideToMove == "black") 1 else 0
    }

    companion object {
        /** Asset path of the bundled copy. */
        const val ASSET = "tutorial/tutorial.json"

        private val json = Json { ignoreUnknownKeys = true }

        /** Decode and validate; malformed content throws [IllegalArgumentException]. */
        fun parse(text: String): TutorialContent {
            val shared = try {
                json.decodeFromString(serializer(), text)
            } catch (e: SerializationException) {
                throw IllegalArgumentException("tutorial.json: ${e.message}", e)
            }
            val steps = shared.quickTour.steps.filter { it.platforms?.contains(Platform.ANDROID) != false }
            val content = shared.copy(quickTour = shared.quickTour.copy(steps = steps))
            content.validate()
            return content
        }
    }

    private fun validate() {
        val pos = quickTour.position
        val board = pos.board
        require(board.size == 24) { "board has ${board.size} cells, not 24" }
        val white = board.filter { it > 0 }.sum()
        val black = -board.filter { it < 0 }.sum()
        require(white == 15 && black == 15) { "board has $white white and $black black checkers, not 15 each" }
        require(pos.sideToMove == "white" || pos.sideToMove == "black") { "sideToMove ${pos.sideToMove}" }
        require(quickTour.steps.isNotEmpty()) { "quick tour has no steps" }
    }
}
