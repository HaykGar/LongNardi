package com.haykg.nardi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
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
import kotlin.math.roundToInt

/** Height of the status line under the board. */
private val STATUS_H = 20.dp

/**
 * The landscape play screen (iOS `GameView`): the shared [PlaySurface] on the board
 * theme's felt, plus the game-over panel. Every action goes straight to [GameSession].
 */
@Composable
fun GameScreen(session: GameSession, onQuit: () -> Unit, onNewGame: () -> Unit) {
    val s by session.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().radialSurface(LocalBoardTheme.current.surface)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            PlaySurface(session, Modifier.fillMaxSize(), settingsMenu = { close ->
                Row(
                    Modifier.fillMaxWidth().pressable(0.94f) { close(); onQuit() }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlyphIcon(Glyph.HOME, Palette.destructiveInk, 14.dp)
                    Text("Quit to main menu", style = ThemeFont.bodyStrong, color = Palette.destructiveInk)
                }
            })
            (s.phase as? Phase.GameOver)?.let { over ->
                GameOverPanel(s.status, over, onHome = onQuit, onNewGame = onNewGame, modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}

/** The controls a coach mark can ring (iOS `PlayControl`). */
enum class PlayControl { BOARD, DICE, CONFIRM, UNDO, REPLAY, SETTINGS, RESIGN }

/** Where each play control is on screen (root coordinates), for the tour's glow (iOS `PlayAnchorKey`). */
class PlayAnchors {
    val rects = mutableStateMapOf<PlayControl, Rect>()
}

/** Publish this control's bounds into [anchors] (no-op without anchors). */
@Composable
fun Modifier.playAnchor(control: PlayControl, anchors: PlayAnchors?): Modifier {
    if (anchors == null) return this
    DisposableEffect(anchors, control) { onDispose { anchors.rects.remove(control) } }
    return onGloballyPositioned { anchors.rects[control] = it.boundsInRoot() }
}

/**
 * The shared play layout (iOS `PlaySurface`), used by the game and the quick tour
 * alike so the tour can never drift from the game: the board as large as its aspect
 * allows between a LEFT band (Replay) and a RIGHT band (Settings, Resign), the
 * on-board dice / Undo / Confirm and the status line under the board. With
 * [anchors], every control publishes its bounds for the tour's coach marks.
 */
@Composable
fun PlaySurface(
    session: GameSession,
    modifier: Modifier = Modifier,
    leftBand: Dp = 82.dp,
    rightBand: Dp = 60.dp,
    compactReplay: Boolean = false,
    alwaysShowConfirm: Boolean = false,
    anchors: PlayAnchors? = null,
    settingsWidth: Dp = 236.dp,
    settingsMenu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
    resignMenu: (@Composable ColumnScope.(close: () -> Unit) -> Unit)? = null,
) {
    val s by session.state.collectAsStateWithLifecycle()
    val theme = LocalBoardTheme.current
    var openMenu by remember { mutableStateOf<PlayControl?>(null) }
    Box(modifier) {
        // The board with the status line right under it; on a tall screen the pair is centred.
        BoxWithConstraints(Modifier.fillMaxSize().padding(start = leftBand, end = rightBand).padding(top = 6.dp)) {
            val fullW = maxWidth
            val boardW = minOf(fullW, (maxHeight - STATUS_H) * BOARD_ASPECT)
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                PlayBoard(s, session, theme, alwaysShowConfirm, anchors,
                    Modifier.width(boardW).height(boardW / BOARD_ASPECT))
                StatusLine(s, Modifier.width(fullW))
            }
        }
        Column(
            Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MenuButton(Glyph.GEAR, theme.settingsKind, PlayControl.SETTINGS, anchors, settingsWidth,
                open = openMenu == PlayControl.SETTINGS,
                onToggle = { openMenu = if (openMenu == PlayControl.SETTINGS) null else PlayControl.SETTINGS },
                onClose = { openMenu = null }, content = settingsMenu)
            if (resignMenu != null) {
                MenuButton(Glyph.FLAG, IconKind.RESIGN, PlayControl.RESIGN, anchors, 220.dp,
                    open = openMenu == PlayControl.RESIGN,
                    disabled = s.phase !is Phase.AwaitingHuman && s.phase !is Phase.BotThinking,
                    onToggle = { openMenu = if (openMenu == PlayControl.RESIGN) null else PlayControl.RESIGN },
                    onClose = { openMenu = null }, content = resignMenu)
            }
        }
        GhostPill(
            s.lastMoveDice?.let { "${it[0]}-${it[1]}" } ?: "",
            Modifier.align(Alignment.CenterStart).padding(start = if (compactReplay) 1.dp else 2.dp)
                .playAnchor(PlayControl.REPLAY, anchors),
            glyph = Glyph.PLAY,
            disabled = !s.canReplay,
            compact = compactReplay,
            onClick = session::replayLastMove,
        )
    }
}

/** A round button with its own parchment popover, anchored under it (iOS `.popover`). */
@Composable
private fun MenuButton(
    glyph: Glyph, kind: IconKind, control: PlayControl, anchors: PlayAnchors?, width: Dp, open: Boolean,
    onToggle: () -> Unit, onClose: () -> Unit, disabled: Boolean = false,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    Box {
        CircleIconButton(glyph, Modifier.playAnchor(control, anchors), kind = kind, disabled = disabled, onClick = onToggle)
        if (open) {
            val shift = with(LocalDensity.current) { 48.dp.roundToPx() }
            Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, shift), onDismissRequest = onClose,
                properties = PopupProperties(focusable = true)) {
                ParchmentCard(width) { content(onClose) }
            }
        }
    }
}

@Composable
private fun PlayBoard(s: GameState, session: GameSession, theme: BoardTheme, alwaysShowConfirm: Boolean,
                      anchors: PlayAnchors?, modifier: Modifier) {
    val yourTurn = s.phase == Phase.AwaitingHuman && !s.replaying
    BoardCanvas(
        board = s.board,
        flipped = s.flipped,
        modifier = modifier.playAnchor(PlayControl.BOARD, anchors),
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
            Row(Modifier.align(Alignment.Center).playAnchor(PlayControl.DICE, anchors),
                horizontalArrangement = Arrangement.spacedBy(dieSize * 0.42f)) {
                for (idx in listOf(first, 1 - first)) {
                    val hasStart = if (doubles) s.startMaskCombined != 0 else s.startMasks[idx] != 0
                    DieFace(
                        value = s.dice[idx], size = dieSize, style = theme.dice,
                        primary = yourTurn && idx == first,
                        disabled = yourTurn && !hasStart,
                        onClick = if (yourTurn) session::toggleDice else null,
                    )
                }
            }
        }
        // Undo centred in the left half, Confirm in the right half (iOS centerHalfControls).
        if (yourTurn) {
            CircleIconButton(Glyph.UNDO, Modifier.align(Alignment.Center).offset { IntOffset(-quarter, 0) }
                .playAnchor(PlayControl.UNDO, anchors), disabled = !s.canUndo, onClick = session::undo)
        }
        if (yourTurn && (s.canConfirm || alwaysShowConfirm)) {
            ConfirmPill(Modifier.align(Alignment.Center).offset { IntOffset(quarter, 0) }
                .playAnchor(PlayControl.CONFIRM, anchors), disabled = !s.canConfirm, onClick = session::confirm)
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
