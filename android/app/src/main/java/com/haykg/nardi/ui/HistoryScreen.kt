package com.haykg.nardi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haykg.nardi.game.Opponent
import com.haykg.nardi.history.SavedGame
import java.text.DateFormat
import java.util.Date

/** The words on a History row (iOS `SavedMatch.opponentLabel` / `MatchRow`). */
object HistoryLabels {
    fun opponent(g: SavedGame): String =
        g.opponent?.let { name -> "vs " + (Opponent.entries.firstOrNull { it.name == name }?.label ?: name) } ?: "Pass & Play"

    fun outcome(g: SavedGame): String =
        (if (g.seat1Won) "Won" else "Lost") + " as " + (if (g.humanIsWhite) "White" else "Black") + (if (g.mars) " (mars)" else "")

    fun count(n: Int): String = "$n ${if (n == 1) "game" else "games"}"

    fun moves(g: SavedGame): String = "${g.turnCount} ${if (g.turnCount == 1) "move" else "moves"}"
}

/** What a confirmation dialog would remove: one game, or all of them. */
private sealed interface PendingDelete {
    data class One(val game: SavedGame) : PendingDelete
    data object All : PendingDelete
}

/**
 * Finished games (iOS `HistoryView`, mockup 1e): a header with Home, the title and
 * the count, then the saved games newest first, ten at a time with "Show N more".
 * Unlike iOS, a game can be deleted (the bin on its row) and the whole history
 * cleared (header), each after a confirmation.
 */
@Composable
fun HistoryScreen(games: List<SavedGame>, onDelete: (String) -> Unit, onClearAll: () -> Unit, onBack: () -> Unit,
                  onReview: (SavedGame) -> Unit = {}) {
    var shown by rememberSaveable { mutableIntStateOf(PAGE) }
    var pending by remember { mutableStateOf<PendingDelete?>(null) }
    val visible = games.take(shown)

    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.history)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Header(games.size, onBack = onBack, onClearAll = { pending = PendingDelete.All })
            if (games.isEmpty()) {
                EmptyState(Modifier.weight(1f))
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    items(visible, key = { it.id }) { g ->
                        GameRow(g, Modifier.widthIn(max = 620.dp).fillMaxWidth(), onReview = { onReview(g) }) {
                            pending = PendingDelete.One(g)
                        }
                    }
                    val more = minOf(PAGE, games.size - shown)
                    if (more > 0) item(key = "more") {
                        Text("Show $more more", style = ThemeFont.bodyStrong, color = Palette.accentSoft,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(top = 2.dp)
                                .background(Palette.fillWarm.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                                .pressable(0.98f) { shown = minOf(shown + PAGE, games.size) }
                                .padding(vertical = 11.dp))
                    }
                }
            }
        }
        pending?.let { p ->
            ConfirmDialog(
                title = if (p is PendingDelete.One) "Delete this game?" else "Clear all history?",
                message = when (p) {
                    is PendingDelete.One -> "${HistoryLabels.opponent(p.game)} · ${HistoryLabels.outcome(p.game)}. " +
                        "It can't be restored."
                    PendingDelete.All -> "All ${HistoryLabels.count(games.size)} will be removed from this device. " +
                        "This can't be undone."
                },
                action = if (p is PendingDelete.One) "Delete" else "Clear all",
                onConfirm = {
                    when (p) {
                        is PendingDelete.One -> onDelete(p.game.id)
                        PendingDelete.All -> { onClearAll(); shown = PAGE }
                    }
                    pending = null
                },
                onCancel = { pending = null },
            )
        }
    }
}

private const val PAGE = 10

@Composable
private fun Header(count: Int, onBack: () -> Unit, onClearAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            GhostPill("Home", glyph = Glyph.CHEVRON_LEFT, onClick = onBack)
        }
        Text("History", style = ThemeFont.screenTitle, color = Palette.cream)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            Text(HistoryLabels.count(count), style = ThemeFont.caption, color = Palette.muted, maxLines = 1)
            if (count > 0) GhostPill("Clear all", glyph = Glyph.TRASH, onClick = onClearAll)
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        GlyphIcon(Glyph.CLOCK, Palette.muted, 44.dp)
        Text("No games yet", style = ThemeFont.sans(17.sp, FontWeight.SemiBold), color = Palette.cream)
        Text("Finish a game and it'll appear here.", style = ThemeFont.sans(15.sp), color = Palette.creamDim,
            textAlign = TextAlign.Center)
    }
}

/** One row: result chip, opponent / outcome / metadata, and the delete button. A tap opens its review. */
@Composable
private fun GameRow(g: SavedGame, modifier: Modifier, onReview: () -> Unit, onDelete: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .background(Palette.rowFill, shape)
            .border(1.dp, Palette.rowStroke, shape)
            .pressable(0.985f, onClick = onReview)
            .padding(vertical = 10.dp, horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ResultChip(won = g.seat1Won, mars = g.mars)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(HistoryLabels.opponent(g), style = ThemeFont.sans(15.sp, FontWeight.Bold), color = Palette.cream)
            Text(HistoryLabels.outcome(g), style = ThemeFont.sans(15.sp),
                color = if (g.seat1Won) Palette.winText else Palette.lossText)
            Text("${HistoryLabels.moves(g)} · ${dateFormat.format(Date(g.dateMillis))}", style = ThemeFont.micro,
                color = Palette.muted)
        }
        GhostPill("Review", glyph = Glyph.CHART, onClick = onReview)
        Box(
            Modifier
                .size(36.dp)
                .background(Palette.fillWarm.copy(alpha = 0.06f), CircleShape)
                .border(1.dp, Palette.strokeWarm.copy(alpha = 0.14f), CircleShape)
                .pressable(0.9f, onClick = onDelete),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.TRASH, Palette.lossText, 16.dp) }
    }
}

private val dateFormat: DateFormat get() = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

/** Colour-coded W/L badge; a star marks a mars (iOS `ResultChip`). */
@Composable
private fun ResultChip(won: Boolean, mars: Boolean) {
    Box(Modifier.size(46.dp)) {
        Box(
            Modifier.size(46.dp).background(Brush.verticalGradient(if (won) Palette.winFill else Palette.lossFill),
                RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { Text(if (won) "W" else "L", style = ThemeFont.sans(20.sp, FontWeight.Bold), color = Color.White) }
        if (mars) GlyphIcon(Glyph.STAR, Palette.marsStar, 13.dp, Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-5).dp))
    }
}

/** A centred parchment card over a dimmed screen; a tap outside cancels. */
@Composable
private fun ConfirmDialog(title: String, message: String, action: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onCancel),
        contentAlignment = Alignment.Center,
    ) {
        ParchmentCard(320.dp, Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {}) {
            Text(title, style = ThemeFont.serif(19.sp, FontWeight.Bold), color = Palette.parchmentInk)
            Text(message, style = ThemeFont.bodyText, color = Palette.parchmentInk.copy(alpha = 0.8f))
            Spacer(Modifier.height(2.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                DialogButton("Cancel", Palette.parchmentInk, Palette.parchmentEdge.copy(alpha = 0.12f), onCancel)
                DialogButton(action, Color.White, Palette.destructiveInk, onConfirm)
            }
        }
    }
}

@Composable
private fun DialogButton(text: String, ink: Color, fill: Color, onClick: () -> Unit) {
    Text(text, style = ThemeFont.bodyStrong, color = ink, maxLines = 1,
        modifier = Modifier.background(fill, CircleShape).pressable(0.95f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp))
}
