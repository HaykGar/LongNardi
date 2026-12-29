package com.haykg.nardi.tutorial

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The Android tutorial renders the shared `shared/tutorial/tutorial.json` (the
 * same file iOS bundles). These pin what the player reads, with the same expected
 * strings as iOS `TutorialContentTests`, so both apps show the same tutorial.
 */
class TutorialContentTest {
    private val shared = File(System.getProperty("nardi.tutorial") ?: error("-Dnardi.tutorial not set"))
    private fun load() = TutorialContent.parse(shared.readText())

    @Test
    fun quickTourStepsInOrder() {
        val tour = load().quickTour
        assertEquals(
            listOf(TourTarget.BOARD, TourTarget.DICE, TourTarget.CONFIRM, TourTarget.UNDO, TourTarget.REPLAY,
                TourTarget.SETTINGS, TourTarget.RESIGN),
            tour.steps.map { it.target },
        )
        assertEquals(listOf("Tap to move", "Your dice", "Confirm your turn", "Undo", "Replay", "Settings", "Resign"),
            tour.steps.map { it.title })
        assertEquals("Once your turn is complete, the green ✓ appears — tap it to lock in your move.", tour.steps[2].body)
        assertEquals("Quick Tour", tour.title)
        assertEquals("FAST TOUR", tour.stepLabel)
        assertEquals("Game over — starting a fresh game", tour.restartNotice)
    }

    /** Dragging a checker is iOS-only, so its step must not reach Android players. */
    @Test
    fun stepsForOtherPlatformsAreLeftOut() {
        assertEquals(false, load().quickTour.steps.any { it.title == "Drag to move" })
        val both = shared.readText().replace("\"platforms\": [\"ios\"]", "\"platforms\": [\"ios\", \"android\"]")
        assertEquals("Drag to move", TutorialContent.parse(both).quickTour.steps[1].title)
    }

    @Test
    fun quickTourPositionIsTheSpreadPositionWithBlackToMove() {
        val pos = load().quickTour.position
        val expected = IntArray(24)
        expected[0] = 6; expected[3] = 2; expected[6] = 2; expected[9] = 2; expected[11] = 3
        expected[12] = -6; expected[15] = -2; expected[18] = -2; expected[21] = -2; expected[23] = -3
        assertArrayEquals(expected, pos.board)
        assertEquals(1, pos.side) // black, in nardi_set_position's side numbering
    }

    @Test
    fun chooserText() {
        val c = load().chooser
        assertEquals("How to play", c.title)
        assertEquals("I know the rules", c.quickTour.title)
        assertEquals("New to Nardi", c.fullLesson.title)
        assertEquals("COMING SOON", c.fullLesson.badge)
        assertEquals(null, c.quickTour.badge)
        assertEquals("Back to Home", c.back)
    }

    @Test
    fun quickTourControlLabels() {
        val l = load().quickTour.labels
        assertEquals("‹ Skip tour", l.skip)
        assertEquals("Back", l.back)
        assertEquals("Next ›", l.next)
        assertEquals("Start playing", l.startPlaying)
        assertEquals("Restart tour", l.restart)
        assertEquals("Animation speed", l.animationSpeed)
        assertEquals("Quit tutorial", l.quit)
        assertEquals("Offer to resign", l.resignHeading)
        assertEquals("Single (oin)", l.resignSingle)
        assertEquals("Mars (double)", l.resignMars)
    }

    @Test
    fun unknownTargetIsRejected() {
        val bad = shared.readText().replace("\"target\": \"dice\"", "\"target\": \"banana\"")
        assertThrows(IllegalArgumentException::class.java) { TutorialContent.parse(bad) }
    }

    @Test
    fun positionWithoutFifteenCheckersEachIsRejected() {
        val bad = shared.readText().replace("\"board\": [6,", "\"board\": [5,")
        assertThrows(IllegalArgumentException::class.java) { TutorialContent.parse(bad) }
    }

    @Test
    fun boardWithWrongCellCountIsRejected() {
        val bad = shared.readText().replace("\"board\": [6,", "\"board\": [6, 0,")
        assertThrows(IllegalArgumentException::class.java) { TutorialContent.parse(bad) }
    }
}
