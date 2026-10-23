package com.haykg.nardi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.GameState
import com.haykg.nardi.game.Phase
import kotlin.math.roundToInt

/** Felt bands kept clear of the board for the chrome (iOS `PlaySurface` right band). */
private val SIDE_BAND = 60.dp
/** Height of the status line under the board. */
private val STATUS_H = 20.dp

/**
 * The landscape play screen (iOS `GameView` + `PlaySurface`): the board as large as
 * the aspect allows between two felt bands, the on-board dice / Undo / Confirm, the
 * Settings button top-right, the status line under the board and the game-over panel.
 * Every action goes straight to [GameSession].
 */
@Composable
fun GameScreen(session: GameSession, onQuit: () -> Unit, onNewGame: () -> Unit) {
    val s by session.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.feltGreen)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            // The board as large as its aspect allows, with the status line right under
            // it; on a tall (tablet) screen the pair is centred vertically.
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = SIDE_BAND).padding(top = 6.dp)) {
                val fullW = maxWidth
                val boardW = minOf(fullW, (maxHeight - STATUS_H) * BOARD_ASPECT)
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    PlayBoard(s, session, Modifier.width(boardW).height(boardW / BOARD_ASPECT))
                    StatusLine(s, Modifier.width(fullW))
                }
            }
            SettingsButton(onQuit, Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 4.dp))
            (s.phase as? Phase.GameOver)?.let { over ->
                GameOverPanel(s.status, over, onHome = onQuit, onNewGame = onNewGame, modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun PlayBoard(s: GameState, session: GameSession, modifier: Modifier) {
    val yourTurn = s.phase == Phase.AwaitingHuman
    BoardCanvas(
        board = s.board,
        flipped = s.flipped,
        modifier = modifier,
        whitePips = s.pips[0],
        blackPips = s.pips[1],
        startMask = if (yourTurn) s.startMaskCombined else 0,
        shortTap = true,
        onTap = if (yourTurn) { cell -> session.tap(cell.row, cell.col) } else null,
    ) { layout ->
        val density = LocalDensity.current
        val quarter = (layout.width * 0.25f).roundToInt()
        // Dice on the centre bar, the die tried first on the left (iOS `orderedDice`).
        if (s.dice[0] > 0 && s.phase !is Phase.GameOver) {
            val dieSize = with(density) { (layout.height * 0.135f).toDp() }
            val first = s.firstDieIndex
            val doubles = s.dice[0] == s.dice[1]
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(dieSize * 0.42f)) {
                for (idx in listOf(first, 1 - first)) {
                    val hasStart = if (doubles) s.startMaskCombined != 0 else s.startMasks[idx] != 0
                    DieFace(
                        value = s.dice[idx], size = dieSize,
                        primary = yourTurn && idx == first,
                        disabled = yourTurn && !hasStart,
                        onClick = if (yourTurn) session::toggleDice else null,
                    )
                }
            }
        }
        // Undo centred in the left half, Confirm in the right half (iOS centerHalfControls).
        if (yourTurn) {
            CircleIconButton(Glyph.UNDO, Modifier.align(Alignment.Center).offset { IntOffset(-quarter, 0) },
                disabled = !s.canUndo, onClick = session::undo)
        }
        if (yourTurn && s.canConfirm) {
            ConfirmPill(Modifier.align(Alignment.Center).offset { IntOffset(quarter, 0) }, onClick = session::confirm)
        }
    }
}

@Composable
private fun StatusLine(s: GameState, modifier: Modifier) {
    val yourTurn = s.phase == Phase.AwaitingHuman
    Text(
        if (s.phase is Phase.GameOver) "" else s.status,
        modifier.height(STATUS_H).padding(top = 2.dp),
        style = ThemeFont.caption,
        color = if (yourTurn) Palette.cream else Palette.creamDim,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}

/** Top-right Settings; its parchment popover holds Quit to main menu. */
@Composable
private fun SettingsButton(onQuit: () -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        CircleIconButton(Glyph.GEAR) { open = !open }
        if (open) {
            val shift = with(LocalDensity.current) { 48.dp.roundToPx() }
            Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, shift), onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true)) {
                val shape = RoundedCornerShape(14.dp)
                Column(
                    Modifier
                        .width(236.dp)
                        .shadow(17.dp, shape)
                        .background(Brush.linearGradient(listOf(Palette.parchmentTop, Palette.parchmentBottom)), shape)
                        .border(1.dp, Palette.parchmentEdge.copy(alpha = 0.3f), shape)
                        .padding(14.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().pressable(0.94f) { open = false; onQuit() }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlyphIcon(Glyph.HOME, Palette.destructiveInk, 14.dp)
                        Text("Quit to main menu", style = ThemeFont.bodyStrong, color = Palette.destructiveInk)
                    }
                }
            }
        }
    }
}

/** iOS game-over panel: the result (winner, oin or mars), then Home / New Game. */
@Composable
private fun GameOverPanel(message: String, over: Phase.GameOver, onHome: () -> Unit, onNewGame: () -> Unit,
                          modifier: Modifier) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .shadow(24.dp, shape)
            .background(Color.Black.copy(alpha = 0.62f), shape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape)
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(message, style = ThemeFont.screenTitle, color = Palette.cream, textAlign = TextAlign.Center)
        Text(
            if (over.mars) "Mars — a double win" else "Oin — a single win",
            style = ThemeFont.caption,
            color = if (over.mars) Palette.marsStar else Palette.creamDim,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            GhostPill("Home", glyph = Glyph.HOME, onClick = onHome)
            PrimaryCta("New Game", Modifier.width(160.dp), minHeight = 44.dp, cornerRadius = 12.dp, onClick = onNewGame)
        }
    }
}
