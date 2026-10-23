package com.haykg.nardi.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.hypot
import kotlin.math.max

/** Tracer screen: the starting board as the engine reports it, on the green felt. */
@Composable
fun StartBoardScreen(viewModel: StartBoardViewModel, versionLabel: String) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Box(
        Modifier
            .fillMaxSize()
            .radialSurface(RadialSurface.feltGreen)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // One flexible element (the board) takes what the caption row leaves.
            val board = state.board
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (board != null) {
                    BoardCanvas(
                        board = board,
                        flipped = state.flipped,
                        modifier = Modifier.fillMaxSize(),
                        whitePips = state.pips[0],
                        blackPips = state.pips[1],
                        startMask = state.startMask,
                    )
                }
            }
            Text(
                caption(state, versionLabel),
                Modifier.fillMaxWidth(),
                color = Palette.creamDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

private fun caption(s: StartBoardState, versionLabel: String): String {
    s.error?.let { return "Engine error: $it" }
    if (s.board == null) return "Loading engine…"
    val side = if (s.sideToMove == 0) "White" else "Black"
    val roll = s.dice?.let { " · rolled ${it[0]}-${it[1]}, ${s.optionCount} option(s)" } ?: ""
    return "$side to move · pips ${s.pips[0]} / ${s.pips[1]}$roll · $versionLabel"
}

/** iOS `RadialBackground`: radius is a fraction of the distance to the farthest corner. */
private fun Modifier.radialSurface(s: RadialSurface): Modifier = drawBehind {
    val c = Offset(size.width * s.centerX, size.height * s.centerY)
    val far = max(
        max(hypot(c.x, c.y), hypot(size.width - c.x, c.y)),
        max(hypot(c.x, size.height - c.y), hypot(size.width - c.x, size.height - c.y)),
    )
    drawRect(Brush.radialGradient(listOf(s.inner, s.outer), c, far * s.radiusFactor))
}
