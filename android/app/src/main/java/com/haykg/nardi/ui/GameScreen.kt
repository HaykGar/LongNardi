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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.GameState
import com.haykg.nardi.game.Phase
import com.haykg.nardi.game.ResignLevel
import kotlin.math.roundToInt

/** Height of the status line under the board. */
private val STATUS_H = 20.dp

/**
 * The landscape play screen (iOS `GameView`): the shared [PlaySurface] on the board
 * theme's felt, with the Settings and Resign menus, plus the centred overlays: the
 * pass & play resign response, the game-over panel and the back-gesture "abandon
 * this game?" prompt. Every action goes straight to [GameSession].
 */
@Composable
fun GameScreen(
    session: GameSession,
    abandonPrompt: Boolean,
    onKeepPlaying: () -> Unit,
    onAbandon: () -> Unit,
    onQuit: () -> Unit,
    onNewGame: () -> Unit,
    settings: PlaySettings = PlaySettings(),
    /** Review the game just finished (null: it wasn't saved, e.g. a dev position). */
    onReview: (() -> Unit)? = null,
) {
    val s by session.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().radialSurface(LocalBoardTheme.current.surface)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            PlaySurface(session, Modifier.fillMaxSize(), covered = abandonPrompt, showPips = settings.showPips,
                settingsMenu = { close ->
                    // iOS GameView settingsPopover, in its order.
                    AnimationSpeedSetting(settings.speed, settings.onSpeed, SettingContext.PARCHMENT)
                    if (s.mode == GameMode.PASS_AND_PLAY) {
                        FlipBoardSetting(settings.autoFlip, settings.onAutoFlip, SettingContext.PARCHMENT)
                    }
                    ShowPipsSetting(settings.showPips, settings.onShowPips, SettingContext.PARCHMENT)
                    ShareGameDataSetting(settings.sharing, settings.onSharing, SettingContext.PARCHMENT)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.parchmentEdge.copy(alpha = 0.25f)))
                    MenuRow(Glyph.HOME, "Quit to main menu", Palette.destructiveInk, null) { close(); onQuit() }
                },
                resignMenu = { close ->
                    SectionLabel("Offer to resign", Palette.parchmentInk.copy(alpha = 0.6f))
                    MenuRow(Glyph.FLAG, "Single (oin)", Palette.parchmentInk, Palette.parchmentEdge.copy(alpha = 0.1f)) {
                        close(); session.resign(ResignLevel.OIN)
                    }
                    MenuRow(Glyph.FLAG_CHECKERED, "Mars (double)", Palette.destructiveInk,
                        Palette.destructiveInk.copy(alpha = 0.14f)) {
                        close(); session.resign(ResignLevel.MARS)
                    }
                })
            val over = s.phase as? Phase.GameOver
            when {
                over != null -> GameOverPanel(s.status, over, onHome = onQuit, onNewGame = onNewGame,
                    onReview = onReview, modifier = Modifier.align(Alignment.Center))
                abandonPrompt -> AbandonPanel(onKeepPlaying, onAbandon, Modifier.align(Alignment.Center))
                s.pendingResign != null -> ResignResponsePanel(s.status, session::respondResign,
                    Modifier.align(Alignment.Center))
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
 * [covered]: a centred panel is up, so the on-board controls step aside.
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
    covered: Boolean = false,
    /** The "Show pip counts" setting. */
    showPips: Boolean = true,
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
                PlayBoard(s, session, theme, alwaysShowConfirm, anchors, covered, showPips,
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
                    open = openMenu == PlayControl.RESIGN && s.canResign,
                    disabled = !s.canResign,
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
                      anchors: PlayAnchors?, covered: Boolean, showPips: Boolean, modifier: Modifier) {
    // A centred panel (game over, resign response, abandon prompt) replaces the
    // on-board controls, so nothing sits under it.
    val panel = covered || s.pendingResign != null || s.phase is Phase.GameOver
    // Input only on the live turn with no panel up; start dots only once a move has landed.
    val yourTurn = s.phase == Phase.AwaitingHuman && !s.replaying && !panel
    val settled = yourTurn && !s.busy
    BoardCanvas(
        board = s.board,
        flipped = s.flipped,
        modifier = modifier.playAnchor(PlayControl.BOARD, anchors),
        whitePips = if (showPips) s.pips[0] else 0,
        blackPips = if (showPips) s.pips[1] else 0,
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
    // The game-over and resign response panels show the message themselves.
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
            RoundAnswer(Glyph.XMARK, Palette.answerNo) { onRespond(false) }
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
                          onReview: (() -> Unit)?, modifier: Modifier) {
    OverlayPanel(modifier) {
        Text(message, style = ThemeFont.screenTitle, color = Palette.cream, textAlign = TextAlign.Center)
        Text(
            if (over.mars) "Mars — a double win" else "Oin — a single win",
            style = ThemeFont.caption,
            color = if (over.mars) Palette.marsStar else Palette.creamDim,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            GhostPill("Home", glyph = Glyph.HOME, onClick = onHome)
            onReview?.let { GhostPill("Review", glyph = Glyph.CHART, onClick = it) }
            PrimaryCta("New Game", Modifier.width(160.dp), minHeight = 44.dp, cornerRadius = 12.dp, onClick = onNewGame)
        }
    }
}
