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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.GameState
import com.haykg.nardi.game.Phase
import com.haykg.nardi.game.ResignLevel
import kotlin.math.roundToInt

/** Felt bands kept clear of the board for the chrome (iOS `PlaySurface` right band). */
private val SIDE_BAND = 60.dp
/** Height of the status line under the board. */
private val STATUS_H = 20.dp

/** Which top-right popover is open (one at a time, as on iOS). */
private enum class Menu { NONE, SETTINGS, RESIGN }

/**
 * The landscape play screen (iOS `GameView` + `PlaySurface`): the board as large as
 * the aspect allows between two felt bands, the on-board dice / Undo / Confirm, the
 * Settings and Resign buttons top-right, the status line under the board, and the
 * centred overlays: the pass & play resign response, the game-over panel and the
 * back-gesture "abandon this game?" prompt. Every action goes straight to [GameSession].
 */
@Composable
fun GameScreen(
    session: GameSession,
    abandonPrompt: Boolean,
    onKeepPlaying: () -> Unit,
    onAbandon: () -> Unit,
    onQuit: () -> Unit,
    onNewGame: () -> Unit,
) {
    val s by session.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.feltGreen)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            // The board as large as its aspect allows, with the status line right under
            // it; on a tall (tablet) screen the pair is centred vertically.
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = SIDE_BAND).padding(top = 6.dp)) {
                val fullW = maxWidth
                val boardW = minOf(fullW, (maxHeight - STATUS_H) * BOARD_ASPECT)
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    PlayBoard(s, session, covered = abandonPrompt, Modifier.width(boardW).height(boardW / BOARD_ASPECT))
                    StatusLine(s, Modifier.width(fullW))
                }
            }
            TopRightControls(s, session, onQuit, Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 4.dp))
            val over = s.phase as? Phase.GameOver
            when {
                over != null -> GameOverPanel(s.status, over, onHome = onQuit, onNewGame = onNewGame,
                    modifier = Modifier.align(Alignment.Center))
                abandonPrompt -> AbandonPanel(onKeepPlaying, onAbandon, Modifier.align(Alignment.Center))
                s.pendingResign != null -> ResignResponsePanel(s.status, session::respondResign,
                    Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun PlayBoard(s: GameState, session: GameSession, covered: Boolean, modifier: Modifier) {
    // A centred panel (game over, resign response, abandon prompt) replaces the
    // on-board controls, so nothing sits under it.
    val panel = covered || s.pendingResign != null || s.phase is Phase.GameOver
    // Input (and the start dots) only on a settled turn with no panel up.
    val yourTurn = s.phase == Phase.AwaitingHuman && !panel
    val settled = yourTurn && !s.busy
    BoardCanvas(
        board = s.board,
        flipped = s.flipped,
        modifier = modifier,
        whitePips = s.pips[0],
        blackPips = s.pips[1],
        startMask = if (settled) s.startMaskCombined else 0,
        shortTap = true,
        onTap = if (yourTurn) { cell -> session.tap(cell.row, cell.col) } else null,
        flight = s.flight,
        flightMs = session.pacing.flightMs.toInt(),
    ) { layout ->
        val density = LocalDensity.current
        val quarter = (layout.width * 0.25f).roundToInt()
        // Dice on the centre bar, the die tried first on the left (iOS `orderedDice`).
        if (s.dice[0] > 0 && !panel) {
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
    // The resign response panel shows the offer itself.
    val hidden = s.phase is Phase.GameOver || s.pendingResign != null
    Text(
        if (hidden) "" else s.status,
        modifier.height(STATUS_H).padding(top = 2.dp),
        style = ThemeFont.caption,
        color = if (yourTurn) Palette.cream else Palette.creamDim,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}

/**
 * Settings in the top-right corner with Resign directly under it (iOS
 * `topRightControls`); each opens its parchment popover under its own button.
 */
@Composable
private fun TopRightControls(s: GameState, session: GameSession, onQuit: () -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(Menu.NONE) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            CircleIconButton(Glyph.GEAR) { menu = if (menu == Menu.SETTINGS) Menu.NONE else Menu.SETTINGS }
            if (menu == Menu.SETTINGS) {
                ParchmentPopover(width = 236.dp, onDismiss = { menu = Menu.NONE }) {
                    MenuRow(Glyph.HOME, "Quit to main menu", Palette.destructiveInk, null) { menu = Menu.NONE; onQuit() }
                }
            }
        }
        Box {
            CircleIconButton(Glyph.FLAG, disabled = !s.canResign, resign = true) {
                menu = if (menu == Menu.RESIGN) Menu.NONE else Menu.RESIGN
            }
            if (menu == Menu.RESIGN && s.canResign) {
                ParchmentPopover(width = 220.dp, onDismiss = { menu = Menu.NONE }) {
                    SectionLabel("Offer to resign", color = Palette.parchmentInk.copy(alpha = 0.6f))
                    MenuRow(Glyph.FLAG, "Single (oin)", Palette.parchmentInk, Palette.parchmentEdge.copy(alpha = 0.1f)) {
                        menu = Menu.NONE; session.resign(ResignLevel.OIN)
                    }
                    MenuRow(Glyph.FLAG_CHECKERED, "Mars (double)", Palette.destructiveInk,
                        Palette.destructiveInk.copy(alpha = 0.14f)) {
                        menu = Menu.NONE; session.resign(ResignLevel.MARS)
                    }
                }
            }
        }
    }
}

/** A parchment popover hanging under its button, right-aligned to it. */
@Composable
private fun ParchmentPopover(width: Dp, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val shift = with(LocalDensity.current) { 48.dp.roundToPx() }
    Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, shift), onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)) {
        val shape = RoundedCornerShape(14.dp)
        Column(
            Modifier
                .width(width)
                .shadow(17.dp, shape)
                .background(Brush.linearGradient(listOf(Palette.parchmentTop, Palette.parchmentBottom)), shape)
                .border(1.dp, Palette.parchmentEdge.copy(alpha = 0.3f), shape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
private fun MenuRow(glyph: Glyph, text: String, ink: Color, fill: Color?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Row(
        Modifier.fillMaxWidth()
            .then(if (fill != null) Modifier.background(fill, shape) else Modifier)
            .pressable(0.94f, onClick = onClick)
            .padding(vertical = if (fill != null) 8.dp else 4.dp, horizontal = if (fill != null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlyphIcon(glyph, ink, 14.dp)
        Text(text, style = ThemeFont.bodyStrong, color = ink)
    }
}

/** A dark rounded panel centred over the board (iOS overlay panels). */
@Composable
private fun OverlayPanel(modifier: Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .widthIn(max = 460.dp)
            // No elevation shadow: under the translucent fill it shows as an inner box.
            .background(Color.Black.copy(alpha = 0.7f), shape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape)
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) { content() }
}

/** iOS pass & play resign response: the offer, then decline (red) / accept (green). */
@Composable
private fun ResignResponsePanel(status: String, onRespond: (Boolean) -> Unit, modifier: Modifier) {
    OverlayPanel(modifier) {
        Text(status, style = ThemeFont.bodyStrong, color = Palette.cream, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(44.dp)) {
            RoundAnswer(Glyph.XMARK, Color(0xFFE5483B)) { onRespond(false) }
            RoundAnswer(Glyph.CHECK, Palette.confirmTop) { onRespond(true) }
        }
    }
}

@Composable
private fun RoundAnswer(glyph: Glyph, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).shadow(6.dp, CircleShape).background(color, CircleShape).pressable(0.9f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, Color.White, 24.dp) }
}

/** Back gesture mid-game: confirm before the game in progress is thrown away. */
@Composable
private fun AbandonPanel(onKeepPlaying: () -> Unit, onAbandon: () -> Unit, modifier: Modifier) {
    OverlayPanel(modifier) {
        Text("Abandon this game?", style = ThemeFont.screenTitle, color = Palette.cream, textAlign = TextAlign.Center)
        Text("The game in progress will be lost.", style = ThemeFont.caption, color = Palette.creamDim)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            GhostPill("Keep playing", onClick = onKeepPlaying)
            PrimaryCta("Abandon", Modifier.width(160.dp), glyph = Glyph.HOME, minHeight = 44.dp, cornerRadius = 12.dp,
                onClick = onAbandon)
        }
    }
}

/** iOS game-over panel: the result (winner, oin or mars), then Home / New Game. */
@Composable
private fun GameOverPanel(message: String, over: Phase.GameOver, onHome: () -> Unit, onNewGame: () -> Unit,
                          modifier: Modifier) {
    OverlayPanel(modifier) {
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
