package com.haykg.nardi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/**
 * Home hero (iOS `HomeView`): wordmark and tagline on the left, action cards on the
 * right, the pair centred and scaled to the screen: Play, Analyze and History.
 */
@Composable
fun HomeScreen(onPlay: () -> Unit, onAnalyze: () -> Unit, onHistory: () -> Unit, onTutorial: () -> Unit, onSettings: () -> Unit, versionLabel: String) {
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.home)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val w = maxWidth.value
            val sidePad = max(28f, w * 0.055f)
            val gap = max(22f, w * 0.038f)
            val avail = max(0f, w - sidePad * 2 - gap)
            val leftW = min(330f, avail * 0.44f)
            val rightW = min(420f, avail * 0.56f)
            Row(
                Modifier.fillMaxSize().padding(horizontal = sidePad.dp),
                horizontalArrangement = Arrangement.spacedBy(gap.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.width(leftW.dp)) {
                    FittedText("Long Nardi", ThemeFont.wordmark, Palette.cream, maxWidth = leftW.dp,
                        modifier = Modifier.padding(vertical = 6.dp))
                    Text("Play the classic tables game against a trained engine — or set up any position and explore the lines.",
                        style = ThemeFont.bodyText, color = Palette.creamDim)
                }
                Column(Modifier.width(rightW.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ActionCard("Play", "Against the engine", onClick = onPlay)
                    ActionCard("Analyze", "Set up a position & run the engine", glyph = Glyph.SCOPE, primary = false,
                        onClick = onAnalyze)
                    ActionCard("History", "Your finished games", glyph = Glyph.LIST, primary = false, onClick = onHistory)
                }
            }
            // iOS ribbon row: Settings, then the tutorial ribbon, bottom-left.
            Row(Modifier.align(Alignment.BottomStart).padding(start = sidePad.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Ribbon(onSettings) { GlyphIcon(Glyph.GEAR, Palette.toastInk, 14.dp, hole = Palette.ribbonGearHole) }
                Ribbon(onTutorial) {
                    GlyphIcon(Glyph.SPARKLES, Palette.toastInk, 13.dp)
                    Text("Take the tutorial ›", style = ThemeFont.sans(12.sp, FontWeight.ExtraBold), color = Palette.accentSoft)
                }
            }
            Text(versionLabel, style = ThemeFont.caption, color = Palette.muted,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = sidePad.dp, bottom = 12.dp))
        }
    }
}

/** Quiet capsule on Home (iOS `RibbonButtonStyle`). */
@Composable
private fun Ribbon(onClick: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier
            .height(32.dp)
            .background(Palette.strokeWarm.copy(alpha = 0.08f), CircleShape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.16f), CircleShape)
            .pressable(0.97f, onClick = onClick)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** One line that shrinks (down to 60%, like iOS `minimumScaleFactor(0.6)`) to fit [maxWidth]. */
@Composable
fun FittedText(text: String, style: TextStyle, color: Color, maxWidth: Dp, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val limit = with(LocalDensity.current) { maxWidth.roundToPx() }
    val fitted = remember(text, style, limit) {
        var size = style.fontSize.value
        val min = size * 0.6f
        while (size > min && measurer.measure(text, style.copy(fontSize = size.sp), maxLines = 1,
                softWrap = false).size.width > limit) size -= 1f
        style.copy(fontSize = size.sp)
    }
    Text(text, modifier, style = fitted, color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
}

/**
 * iOS Home `ActionCard`. Primary: the orange gradient Play card. Secondary: the
 * tan-bordered translucent wood card (History).
 */
@Composable
private fun ActionCard(title: String, subtitle: String, glyph: Glyph = Glyph.PLAY, primary: Boolean = true,
                       onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val surface = if (primary) {
        Modifier.shadow(8.dp, shape)
            .background(Brush.verticalGradient(listOf(Palette.accentTop, Palette.accentBottom)), shape)
    } else {
        Modifier.background(Brush.verticalGradient(listOf(Palette.homeNavCardTop, Palette.homeNavCardBottom)), shape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .then(surface)
            .pressable(0.965f, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = if (primary) 20.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            GlyphIcon(glyph, if (primary) Color.White else Palette.accentSoft, 20.dp)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = ThemeFont.cardTitle, color = if (primary) Color.White else Palette.cream)
            Text(subtitle, style = ThemeFont.caption,
                color = if (primary) Color.White.copy(alpha = 0.82f) else Palette.creamDim)
        }
    }
}
