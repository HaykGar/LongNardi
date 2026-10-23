package com.haykg.nardi.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haykg.nardi.analyzer.AnalyzerSession
import com.haykg.nardi.analyzer.AnalyzerState
import com.haykg.nardi.analyzer.EditTool
import com.haykg.nardi.analyzer.PositionEditor
import java.util.Locale

/** The words on the analyzer screen (iOS `AnalyzeScreen`). */
object AnalyzerLabels {
    fun side(s: Int) = if (s == 1) "Black" else "White"
    fun eval(v: Float?): String = v?.let { String.format(Locale.US, "%+.3f", it) } ?: "—"
    fun onBoard(e: PositionEditor) = "On board — White ${e.placed(false)} · Black ${e.placed(true)}"
    fun bank(e: PositionEditor) = "Bank — White ${e.bank(false)} · Black ${e.bank(true)}"
    /** The auto-detected endgame flags ("Endgame — White 13 off"), or null when neither colour is in one. */
    fun endgame(e: PositionEditor): String? {
        val parts = listOf(false, true).filter { e.isEndgame(it) }
            .map { "${if (it) "Black" else "White"} ${e.borneOff(it)} off" }
        return if (parts.isEmpty()) null else "Endgame — " + parts.joinToString(" · ")
    }
}

/**
 * The analyzer (iOS `AnalyzeScreen`, mockups 2a + 2b): the position editor, or the
 * analysis of a position with the eval bar pinned to the original side. Opened
 * from a review it is an analysis of the played game only (no editing), and Done
 * goes back to the review.
 */
@Composable
fun AnalyzerScreen(
    phase: AnalyzerPhase,
    editor: PositionEditor,
    editorFromAnalysis: Boolean,
    session: AnalyzerSession,
    onEdit: (PositionEditor.() -> PositionEditor) -> Unit,
    onAnalyze: () -> Unit,
    onEditPosition: () -> Unit,
    onClose: () -> Unit,
) {
    val s by session.state.collectAsStateWithLifecycle()
    val analyzing = phase == AnalyzerPhase.ANALYZING
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.analysis)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 8.dp)) {
            TopBar(
                title = when {
                    !analyzing -> "Set Up Position"
                    s.review -> "Game Review"
                    else -> "Analysis"
                },
                left = {
                    if (analyzing && s.review) GhostPill("Done", glyph = Glyph.CHEVRON_LEFT, onClick = onClose)
                    else GhostPill("Close", glyph = Glyph.XMARK, onClick = onClose)
                },
                right = {
                    when {
                        analyzing && !s.review -> GhostPill("Edit", onClick = onEditPosition)
                        !analyzing && editorFromAnalysis ->
                            GhostPill("Back", glyph = Glyph.CHEVRON_LEFT, disabled = editor.validationError != null,
                                onClick = onAnalyze)
                    }
                },
            )
            if (analyzing) AnalysisBody(s, session, Modifier.weight(1f))
            else EditorBody(editor, onEdit, onAnalyze, Modifier.weight(1f))
        }
    }
}

@Composable
private fun TopBar(title: String, left: @Composable () -> Unit, right: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { left() }
        Text(title, style = ThemeFont.screenTitle, color = Palette.cream)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { right() }
    }
}

// Editor (2a)

private val EDITOR_PANEL = 250.dp
private val ANALYSIS_PANEL = 236.dp
private val GAP = 16.dp
private const val HINT_H = 18

@Composable
private fun EditorBody(
    e: PositionEditor,
    onEdit: (PositionEditor.() -> PositionEditor) -> Unit,
    onAnalyze: () -> Unit,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp)) {
        val boardW = minOf(maxWidth - EDITOR_PANEL - GAP, (maxHeight - HINT_H.dp) * BOARD_ASPECT)
        Row(Modifier.align(Alignment.Center).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(GAP),
            verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BoardCanvas(
                    board = e.board, flipped = false,
                    modifier = Modifier.width(boardW).height(boardW / BOARD_ASPECT),
                    off = intArrayOf(e.borneOff(false), e.borneOff(true)),
                    onTap = { c -> onEdit { tap(c.row, c.col) } },
                    onLongPress = { c -> onEdit { longPress(c.row, c.col) } },
                )
                Text("Tap a point to add · long-press to remove", Modifier.height(HINT_H.dp).padding(top = 4.dp),
                    style = ThemeFont.micro, color = Palette.muted)
            }
            Column(Modifier.width(EDITOR_PANEL).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel("Place / Remove")
                    SegmentedChips(EditTool.entries, e.tool, { it.label }) { t -> onEdit { withTool(t) } }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(AnalyzerLabels.onBoard(e), style = ThemeFont.micro, color = Palette.muted)
                        Text(AnalyzerLabels.bank(e), style = ThemeFont.micro, color = Palette.muted)
                        AnalyzerLabels.endgame(e)?.let { Text(it, style = ThemeFont.micro, color = Palette.accentSoft) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SectionLabel("First to move") }
                        Box(Modifier.width(140.dp)) {
                            SegmentedChips(listOf(0, 1), e.sideToMove, { AnalyzerLabels.side(it) }) { side ->
                                onEdit { withSideToMove(side) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostPill("Clear") { onEdit { cleared() } }
                        GhostPill("Standard Start") { onEdit { standardStart() } }
                    }
                    val error = e.validationError
                    Text(
                        e.status.ifEmpty { error ?: "Ready to analyze." },
                        style = ThemeFont.caption,
                        color = if (error == null && e.status.isEmpty()) Palette.winText else Palette.muted,
                    )
                }
                // Pinned, so it never scrolls out of reach; dimmed while the position is invalid.
                PrimaryCta("Analyze", Modifier.fillMaxWidth().alpha(if (e.validationError == null) 1f else 0.4f),
                    glyph = Glyph.PLAY, minHeight = 44.dp, cornerRadius = 12.dp) {
                    if (e.validationError == null) onAnalyze()
                }
            }
        }
    }
}

// Analysis (2b)

@Composable
private fun AnalysisBody(s: AnalyzerState, session: AnalyzerSession, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EvalBar(s.eval, AnalyzerLabels.side(s.anchor))
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val boardW = minOf(maxWidth - ANALYSIS_PANEL - GAP, maxHeight * BOARD_ASPECT)
            Row(Modifier.align(Alignment.Center).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(GAP),
                verticalAlignment = Alignment.CenterVertically) {
                AnalysisBoard(s, session, Modifier.width(boardW).height(boardW / BOARD_ASPECT))
                RightPanel(s, session, Modifier.width(ANALYSIS_PANEL).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun AnalysisBoard(s: AnalyzerState, session: AnalyzerSession, modifier: Modifier) {
    val playable = s.active && s.diceApplied && !s.noLegalMoves && !s.canConfirm && !s.isTerminal
    BoardCanvas(
        board = s.board,
        flipped = s.flipped,
        modifier = modifier,
        whitePips = s.pips[0],
        blackPips = s.pips[1],
        startMask = if (playable && !s.busy) s.startMaskCombined else 0,
        onTap = if (playable) { c -> session.tap(c.row, c.col) } else null,
        flight = s.flight,
        flightMs = session.pacing.flightMs.toInt(),
    ) {
        // The on-board Confirm once the turn is complete (iOS: the centre check pill).
        if (s.canConfirm && !s.busy) ConfirmPill(Modifier.align(Alignment.Center), onClick = session::confirm)
    }
}

/** The eval in the original side's frame (iOS `EvalBar`): [-2, +2] as a filled track. */
@Composable
private fun EvalBar(v: Float?, anchor: String) {
    val frac by animateFloatAsState(v?.let { (it.coerceIn(-2f, 2f) + 2f) / 4f } ?: 0.5f, tween(260), label = "eval")
    val positive = (v ?: 0f) >= 0f
    Row(Modifier.fillMaxWidth().height(20.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Eval · $anchor", style = ThemeFont.caption, color = Palette.muted)
        Box(Modifier.weight(1f).height(8.dp).background(Color.White.copy(alpha = 0.12f), CircleShape)) {
            Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(
                Brush.horizontalGradient(if (positive) listOf(Palette.confirmBottom, Palette.evalPos)
                else listOf(Palette.lossFill[1], Palette.lossFill[0])), CircleShape))
        }
        Text(AnalyzerLabels.eval(v), style = ThemeFont.sans(14.sp, FontWeight.ExtraBold),
            color = if (positive) Palette.evalPos else Palette.evalNeg)
    }
}

@Composable
private fun RightPanel(s: AnalyzerState, session: AnalyzerSession, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            DieWithSteppers(s, session, slot = 0)
            DieWithSteppers(s, session, slot = 1)
        }
        val rollOff = s.rollLocked || s.busy
        val shape = RoundedCornerShape(9.dp)
        Row(
            Modifier.fillMaxWidth().alpha(if (rollOff) 0.4f else 1f)
                .background(Palette.fillWarm.copy(alpha = 0.08f), shape)
                .border(1.dp, Palette.strokeWarm.copy(alpha = 0.2f), shape)
                .pressable(0.96f, enabled = !rollOff, onClick = session::randomizeDice)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.SHUFFLE, Palette.accentSoft, 13.dp)
            Text("Roll random", style = ThemeFont.caption, color = Palette.accentSoft)
        }
        if (s.hasGameDice) {
            val off = s.movedThisTurn || s.busy
            Box(Modifier.fillMaxWidth().alpha(if (off) 0.5f else 1f)
                .background(Palette.accentSoft.copy(alpha = 0.1f), RoundedCornerShape(10.dp))
                .padding(horizontal = 11.dp, vertical = 8.dp)) {
                PillToggle(s.useGameDice, onChange = { if (!off) session.setUseGameDice(it) }) {
                    Text("Dice from game", style = ThemeFont.micro, color = Palette.accentSoft)
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s.status, style = ThemeFont.micro, color = Palette.muted, textAlign = TextAlign.Center)
            if (s.hasGameDice && !s.onGameLine) {
                Text("Off the game line — Back to rejoin", style = ThemeFont.sans(10.sp, FontWeight.SemiBold),
                    color = Palette.accentSoft, textAlign = TextAlign.Center)
            }
        }
        // Back (left) · Pass (centre, when no legal move) · Next (right, following the game).
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GhostPill("Back", glyph = Glyph.CHEVRON_LEFT, disabled = !s.canUndo || s.busy, onClick = session::undo)
            Spacer(Modifier.weight(1f))
            if (s.noLegalMoves && !s.busy) GhostPill("Pass", onClick = session::pass)
            Spacer(Modifier.weight(1f))
            if (s.hasGameDice) {
                GhostPill("Next ›", disabled = !s.canFollowGame || s.busy, onClick = session::followGame)
            }
        }
    }
}

/** One die between its - / + steppers; tapping the die swaps which die plays first. */
@Composable
private fun DieWithSteppers(s: AnalyzerState, session: AnalyzerSession, slot: Int) {
    val idx = s.dieIndex(slot)
    val locked = s.diceLocked || s.busy
    val doubles = s.dice[0] == s.dice[1]
    val hasStart = if (doubles) s.startMaskCombined != 0 else s.startMasks[idx] != 0
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        StepButton(Glyph.MINUS, !locked) { session.stepDie(slot, -1) }
        DieFace(s.dice[idx], 38.dp, style = LocalBoardTheme.current.dice, primary = slot == 0 && s.diceApplied,
            disabled = s.diceApplied && !hasStart, onClick = session::toggleTryFirst)
        StepButton(Glyph.PLUS, !locked) { session.stepDie(slot, 1) }
    }
}

/** A small wood +/- stepper (iOS `StepButton`). */
@Composable
private fun StepButton(glyph: Glyph, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier.size(26.dp).alpha(if (enabled) 1f else 0.4f)
            .background(Palette.fillWarm.copy(alpha = 0.09f), shape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.2f), shape)
            .pressable(0.9f, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, Palette.buttonInk, 12.dp) }
}
