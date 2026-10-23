package com.haykg.nardi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.Opponent
import kotlin.math.min

/**
 * New-game setup (iOS `PlaySetupView`): vs Computer (pick the bot and who moves
 * first) or Pass & Play, then Start. Title and CTA on the left, the choices on the right.
 */
@Composable
fun PlaySetupScreen(config: PlayConfig, onChange: (PlayConfig) -> Unit, onStart: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.home)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            // iOS: 48pt side padding, a 420pt choice column and a 34pt gap; narrower
            // screens shrink the choice column rather than overlap the title block.
            val side = if (maxWidth.value < 760f) 32f else 48f
            val rightW = min(420f, (maxWidth.value - 2 * side - 34f) * 0.52f)
            // On a tablet the pair is capped and centred instead of pushed to the edges.
            Row(
                Modifier.align(Alignment.Center).widthIn(max = 1000.dp).fillMaxSize()
                    .padding(horizontal = side.dp, vertical = 16.dp).padding(top = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(34.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("New Game", style = ThemeFont.serif(48.sp, FontWeight.Bold), color = Palette.cream, maxLines = 1)
                    Text("Choose who you're up against, then who moves first.", style = ThemeFont.bodyText,
                        color = Palette.creamDim, modifier = Modifier.widthIn(max = 280.dp))
                    Spacer(Modifier.height(4.dp))
                    PrimaryCta("Start Game", Modifier.widthIn(max = 300.dp).fillMaxWidth(), glyph = Glyph.PLAY, onClick = onStart)
                }
                Column(Modifier.width(rightW.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ChoiceCard("Mode") {
                        SegmentedChips(GameMode.entries, config.mode, { it.label }) { onChange(config.copy(mode = it)) }
                    }
                    if (config.mode == GameMode.VS_COMPUTER) {
                        ChoiceCard("Opponent") {
                            SegmentedChips(Opponent.entries, config.opponent, { it.label }) { onChange(config.copy(opponent = it)) }
                        }
                        ChoiceCard("You play") {
                            SegmentedChips(FirstMove.entries, config.first, { it.label }) { onChange(config.copy(first = it)) }
                        }
                    } else {
                        ChoiceCard("Pass & Play") {
                            Text("Two players, one device. The board flips to the active player each turn.",
                                style = ThemeFont.caption, color = Palette.creamDim)
                        }
                    }
                }
            }
            GhostPill("Home", Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 16.dp),
                glyph = Glyph.CHEVRON_LEFT, onClick = onBack)
        }
    }
}

/** A tan-bordered cognac card with a small uppercase caption (iOS `ChoiceCard`). */
@Composable
private fun ChoiceCard(title: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.linearGradient(listOf(Palette.homeNavCardTop, Palette.homeNavCardBottom)), shape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionLabel(title)
        content()
    }
}
