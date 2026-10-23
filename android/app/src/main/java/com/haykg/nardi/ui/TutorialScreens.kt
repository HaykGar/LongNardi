package com.haykg.nardi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.Phase
import com.haykg.nardi.tutorial.TourTarget
import com.haykg.nardi.tutorial.TutorialContent
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.delay

private fun TourTarget.control(): PlayControl = when (this) {
    TourTarget.BOARD -> PlayControl.BOARD
    TourTarget.DICE -> PlayControl.DICE
    TourTarget.CONFIRM -> PlayControl.CONFIRM
    TourTarget.UNDO -> PlayControl.UNDO
    TourTarget.REPLAY -> PlayControl.REPLAY
    TourTarget.SETTINGS -> PlayControl.SETTINGS
    TourTarget.RESIGN -> PlayControl.RESIGN
}

/**
 * "How to play" (iOS `TutorialChooserView`): the quick UI tour, or the full rules
 * lesson (not built yet, shown disabled with its badge). All text is shared data.
 */
@Composable
fun TutorialChooserScreen(content: TutorialContent, onQuickTour: () -> Unit, onBack: () -> Unit) {
    val text = content.chooser
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.home)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val w = maxWidth.value
            val sidePad = max(28f, w * 0.05f)
            val gap = max(20f, w * 0.03f)
            val avail = max(0f, w - sidePad * 2 - gap)
            val leftW = min(340f, avail * 0.44f)
            val rightW = min(420f, avail * 0.56f)
            Row(
                Modifier.fillMaxSize().padding(horizontal = sidePad.dp),
                horizontalArrangement = Arrangement.spacedBy(gap.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.width(leftW.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    FittedText(text.title, ThemeFont.serif(40.sp, FontWeight.Bold), Palette.cream, maxWidth = leftW.dp)
                    Text(text.intro, style = ThemeFont.bodyText, color = Palette.creamDim)
                    Row(
                        Modifier.padding(top = 4.dp).pressable(0.96f, onClick = onBack),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GlyphIcon(Glyph.CHEVRON_LEFT, Palette.muted, 11.dp)
                        Text(text.back, style = ThemeFont.caption, color = Palette.muted)
                    }
                }
                Column(Modifier.width(rightW.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    val shape = RoundedCornerShape(18.dp)
                    ChooserCard(Glyph.BOLT, Color.White, text.quickTour, Color.White, Color.White.copy(alpha = 0.85f),
                        Modifier.shadow(8.dp, shape)
                            .background(Brush.verticalGradient(listOf(Palette.accentTop, Palette.accentBottom)), shape)
                            .pressable(0.965f, onClick = onQuickTour))
                    Box(
                        Modifier
                            .background(Brush.linearGradient(listOf(Palette.homeNavCardTop, Palette.homeNavCardBottom)), shape)
                            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape),
                    ) {
                        ChooserCard(Glyph.SPARKLES, Palette.accentSoft, text.fullLesson, Palette.cream, Palette.creamDim,
                            Modifier.graphicsAlpha(0.82f))
                        text.fullLesson.badge?.let { badge ->
                            Text(badge, Modifier.align(Alignment.TopEnd).padding(14.dp)
                                .background(Palette.accentSoft.copy(alpha = 0.15f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp),
                                color = Palette.accentSoft)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.graphicsAlpha(a: Float) = graphicsLayer { alpha = a }

@Composable
private fun ChooserCard(icon: Glyph, iconColor: Color, card: TutorialContent.Card, titleColor: Color, subColor: Color,
                        modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) { GlyphIcon(icon, iconColor, 20.dp) }
        Spacer(Modifier.width(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(card.title, style = ThemeFont.cardTitle, color = titleColor)
            Text(card.subtitle, style = ThemeFont.caption, color = subColor)
        }
    }
}

/**
 * The quick tour (iOS `TutorialView`): a guided walkthrough over a REAL,
 * interactive game ([session], the tutorial's own engine) rendered by the same
 * [PlaySurface] as the play screen, with a coach card beside it. Each step's glow
 * rings the true control through the anchors the surface publishes. Next / Back /
 * Restart never gate play. A finished tutorial game flashes a notice, then resets.
 */
@Composable
fun TourScreen(
    content: TutorialContent,
    session: GameSession,
    startStep: Int,
    animationSpeed: AnimationSpeed,
    onAnimationSpeed: (AnimationSpeed) -> Unit,
    onRestartGame: () -> Unit,
    onSkip: () -> Unit,
    onStartPlaying: () -> Unit,
) {
    val tour = content.quickTour
    val steps = tour.steps
    var step by remember { mutableStateOf(startStep.coerceIn(0, steps.size - 1)) }
    val current = steps[step]
    val anchors = remember { PlayAnchors() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val s by session.state.collectAsStateWithLifecycle()
    var restarting by remember { mutableStateOf(false) }

    LaunchedEffect(s.phase is Phase.GameOver) {
        if (s.phase is Phase.GameOver && !restarting) {
            restarting = true
            delay(1500)
            onRestartGame()
            restarting = false
        }
    }

    Box(
        Modifier.fillMaxSize().radialSurface(LocalBoardTheme.current.surface)
            .onGloballyPositioned { origin = it.boundsInRoot().topLeft },
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Header: Skip on the left, the title centred.
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp).height(40.dp)) {
                Box(Modifier.width(96.dp).fillMaxHeight().pressable(0.96f, onClick = onSkip),
                    contentAlignment = Alignment.CenterStart) {
                    Text(tour.labels.skip, style = ThemeFont.bodyStrong, color = Palette.creamDim)
                }
                Text(tour.title, Modifier.align(Alignment.Center), style = ThemeFont.serif(17.sp, FontWeight.Bold),
                    color = Palette.cream)
            }
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 10.dp).padding(bottom = 8.dp)) {
                val coachW = min(240f, max(206f, maxWidth.value * 0.26f)).dp
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PlaySurface(
                        session, Modifier.weight(1f).fillMaxHeight(),
                        leftBand = 60.dp, rightBand = 50.dp, compactReplay = true, alwaysShowConfirm = true,
                        anchors = anchors,
                        settingsMenu = { close ->
                            SectionLabel(tour.labels.animationSpeed, Palette.parchmentInk.copy(alpha = 0.6f))
                            SegmentedChips(AnimationSpeed.entries, animationSpeed, { it.label }, parchment = true,
                                onSelect = onAnimationSpeed)
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.parchmentEdge.copy(alpha = 0.25f)))
                            MenuRow(Glyph.HOME, tour.labels.quit, Palette.destructiveInk) { close(); onSkip() }
                        },
                        // Illustrative only: resigning would end the tutorial game, so the
                        // options just close the menu (as on iOS).
                        resignMenu = { close ->
                            SectionLabel(tour.labels.resignHeading, Palette.parchmentInk.copy(alpha = 0.6f))
                            MenuRow(Glyph.FLAG, tour.labels.resignSingle, Palette.parchmentInk,
                                Palette.parchmentEdge.copy(alpha = 0.1f), onClick = close)
                            MenuRow(Glyph.FLAG_CHECKERED, tour.labels.resignMars, Palette.destructiveInk,
                                Palette.destructiveInk.copy(alpha = 0.14f), onClick = close)
                        },
                    )
                    CoachCard(tour, step, Modifier.width(coachW),
                        onBack = { step = max(step - 1, 0) },
                        onNext = { step = min(step + 1, steps.size - 1) },
                        onRestart = { step = 0 },
                        onStartPlaying = onStartPlaying)
                }
            }
        }

        anchors.rects[current.target.control()]?.let { rect ->
            TourGlow(rect.translate(-origin.x, -origin.y), cornerRadius = if (current.target == TourTarget.BOARD) 14.dp else 22.dp)
        }

        AnimatedVisibility(restarting, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
            Text(tour.restartNotice, Modifier.background(Color.Black.copy(alpha = 0.75f), CircleShape)
                .padding(horizontal = 18.dp, vertical = 12.dp), style = ThemeFont.bodyStrong, color = Palette.cream)
        }
    }
}

@Composable
private fun MenuRow(glyph: Glyph, text: String, color: Color, fill: Color? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Row(
        Modifier.fillMaxWidth()
            .then(if (fill != null) Modifier.background(fill, shape) else Modifier)
            .pressable(0.95f, onClick = onClick)
            .padding(vertical = if (fill != null) 8.dp else 4.dp, horizontal = if (fill != null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlyphIcon(glyph, color, 14.dp, hole = Palette.parchmentBottom)
        Text(text, style = ThemeFont.bodyStrong, color = color)
    }
}

/** The parchment coach card: step header, title, body, progress dots, Back / Next or Start playing. */
@Composable
private fun CoachCard(
    tour: TutorialContent.QuickTour, step: Int, modifier: Modifier,
    onBack: () -> Unit, onNext: () -> Unit, onRestart: () -> Unit, onStartPlaying: () -> Unit,
) {
    val steps = tour.steps
    val current = steps[step]
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.fillMaxWidth()
                .shadow(12.dp, shape)
                .background(Brush.linearGradient(listOf(Palette.parchmentTop, Palette.parchmentBottom)), shape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("${tour.stepLabel} · ${step + 1} / ${steps.size}",
                style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 0.5.sp),
                color = Palette.accentBottom)
            FittedText(current.title, ThemeFont.serif(18.sp, FontWeight.Bold), Palette.parchmentInk, maxWidth = 212.dp)
            Text(current.body, style = ThemeFont.sans(13.sp, FontWeight.SemiBold), color = Color(0xFF5A4426))
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in steps.indices) {
                    Box(Modifier.size(7.dp).background(
                        if (i == step) Palette.accentBottom else Palette.parchmentEdge.copy(alpha = 0.3f), CircleShape))
                }
            }
            Row(Modifier.padding(top = 2.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val btn = RoundedCornerShape(11.dp)
                if (step > 0) {
                    Text(tour.labels.back, Modifier.background(Palette.parchmentEdge.copy(alpha = 0.12f), btn)
                        .pressable(0.95f, onClick = onBack).padding(vertical = 9.dp, horizontal = 14.dp),
                        style = ThemeFont.bodyStrong, color = Color(0xFF6E4326))
                }
                if (step < steps.size - 1) {
                    Text(tour.labels.next, Modifier.weight(1f)
                        .background(Brush.verticalGradient(listOf(Palette.accentTop, Palette.accentBottom)), btn)
                        .pressable(0.95f, onClick = onNext).padding(vertical = 10.dp),
                        style = ThemeFont.buttonLabel, color = Color.White, textAlign = TextAlign.Center, maxLines = 1)
                } else {
                    Row(Modifier.weight(1f)
                        .background(Brush.verticalGradient(listOf(Palette.confirmTop, Palette.confirmBottom)), btn)
                        .pressable(0.95f, onClick = onStartPlaying).padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        GlyphIcon(Glyph.PLAY, Color.White, 12.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(tour.labels.startPlaying, style = ThemeFont.buttonLabel, color = Color.White, maxLines = 1)
                    }
                }
            }
        }
        Row(Modifier.pressable(0.95f, onClick = onRestart), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            GlyphIcon(Glyph.UNDO, Palette.muted, 11.dp)
            Text(tour.labels.restart, style = ThemeFont.micro, color = Palette.muted)
        }
    }
}

/** A pulsing accent ring over the highlighted control (iOS `TourGlow`), 4dp outside its bounds. */
@Composable
private fun TourGlow(rect: Rect, cornerRadius: androidx.compose.ui.unit.Dp) {
    val pulse by rememberInfiniteTransition(label = "glow").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
    val density = LocalDensity.current
    val pad = with(density) { 4.dp.toPx() }
    val r = Rect(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad)
    with(density) {
        Box(
            Modifier
                .offset(r.left.toDp(), r.top.toDp())
                .size(r.width.toDp(), r.height.toDp())
                .drawBehind {
                    val radius = CornerRadius(cornerRadius.toPx())
                    val glow = Palette.accentSoft
                    // Soft halo (iOS shadow radius 8..16), then the 3pt ring.
                    for (k in 1..4) {
                        val spread = (2f + 3f * pulse) * k * density.density / 2
                        drawRoundRect(glow.copy(alpha = (0.18f + 0.1f * pulse) / k), Offset(-spread, -spread),
                            Size(size.width + 2 * spread, size.height + 2 * spread),
                            CornerRadius(radius.x + spread), style = Stroke(2 * spread))
                    }
                    drawRoundRect(glow.copy(alpha = 0.75f + 0.25f * pulse), cornerRadius = radius,
                        style = Stroke(3.dp.toPx()))
                },
        )
    }
}
