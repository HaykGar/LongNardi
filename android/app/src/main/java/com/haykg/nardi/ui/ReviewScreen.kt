package com.haykg.nardi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.review.CachedReview
import com.haykg.nardi.review.ReviewPosition
import com.haykg.nardi.review.ReviewState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The words on the Review screen (iOS `GameReviewView`). */
object ReviewLabels {
    fun side(s: Int) = if (s == 1) "Black" else "White"

    fun move(index: Int, p: ReviewPosition): String =
        if (p.mover < 0) "Start position"
        else "Move $index: ${side(p.mover)} ${p.dice[0]}-${p.dice[1]} · ${p.caption}"

    /** "best … vs played …" on a turn that lost something (as iOS, more than 0.005). */
    fun blunder(p: ReviewPosition): String? {
        val d = p.blunder ?: return null
        val best = p.best ?: return null
        val played = p.played ?: return null
        return if (d > 0.005f) "best ${fmt("%+.2f", best)} vs played ${fmt("%+.2f", played)}" else null
    }

    fun eval(v: Float?): String = v?.let { fmt("%+.3f", it) } ?: "—"

    fun counterfactual(o: CounterfactualOutcome?): String = when {
        o == null -> "—"
        !o.finished -> "Unresolved"
        else -> (if (o.reviewedWon) "Win" else "Loss") + if (o.mars) " (mars)" else ""
    }

    fun biggestBlunder(point: Int, delta: Float) = "Biggest blunder: move $point (${fmt("%+.2f", -delta)})"

    private fun fmt(f: String, v: Float) = String.format(Locale.US, f, v)
}

/**
 * Post-game review (iOS `GameReviewView`, mockup 2c): progress while the engine
 * computes, then the board on the left; on the right the eval graph (reviewed
 * side's view, biggest blunder marked: tap it to jump there), whole-game stats,
 * the move caption, a scrubber with arrows and "Open in Analyzer". [index] is the
 * scrubber position, held by the caller so it survives a trip to the analyzer;
 * [onAnalyze] opens the analyzer from that position.
 */
@Composable
fun ReviewScreen(state: ReviewState, index: Int, onIndex: (Int) -> Unit, onDone: () -> Unit,
                 onAnalyze: (Int) -> Unit = {}) {
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.analysis)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 8.dp)) {
            Header(onDone)
            when (state) {
                is ReviewState.Ready -> key(state.game.id) {
                    ReviewContent(state.review, index, onIndex, onAnalyze, Modifier.weight(1f))
                }
                is ReviewState.Failed -> Message("Couldn't analyze this game", state.message, Modifier.weight(1f))
                is ReviewState.Computing -> Progress(state.progress, Modifier.weight(1f))
                ReviewState.Idle -> Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Header(onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            GhostPill("Done", glyph = Glyph.CHEVRON_LEFT, onClick = onDone)
        }
        Text("Game Review", style = ThemeFont.screenTitle, color = Palette.cream)
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun Progress(progress: Float, modifier: Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        Text("Analyzing game…", style = ThemeFont.micro, color = Palette.creamDim)
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.width(220.dp),
            color = Palette.accentSoft, trackColor = Palette.fillWarm.copy(alpha = 0.12f), drawStopIndicator = {},
        )
        Text("${(progress.coerceIn(0f, 1f) * 100).toInt()}%", style = ThemeFont.micro, color = Palette.muted)
    }
}

@Composable
private fun Message(title: String, detail: String, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Text(title, style = ThemeFont.sans(17.sp, FontWeight.SemiBold), color = Palette.cream)
        Text(detail, style = ThemeFont.micro, color = Palette.muted)
    }
}

/**
 * Board + side panel. The panel is as tall as the board (or a minimum on short
 * phones); its fixed pieces take their height and the eval graph gets the rest,
 * so it fits any landscape size instead of overflowing.
 */
@Composable
private fun ReviewContent(review: CachedReview, rawIndex: Int, onIndex: (Int) -> Unit, onAnalyze: (Int) -> Unit,
                          modifier: Modifier) {
    val last = review.points.size - 1
    val index = rawIndex.coerceIn(0, maxOf(0, last))
    val pt = review.points.getOrNull(index) ?: return
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val gap = 18.dp
        val columnW = (maxWidth * 0.36f).coerceIn(226.dp, 288.dp)
        val boardW = minOf(maxWidth - columnW - gap, maxHeight * BOARD_ASPECT)
        val boardH = boardW / BOARD_ASPECT
        val rowH = maxOf(boardH, minOf(maxHeight, 330.dp))
        val tight = rowH < 380.dp
        Row(Modifier.align(Alignment.Center).height(rowH), horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically) {
            ReviewBoard(pt, review.reviewSide == 1, Modifier.width(boardW).height(boardH))
            Column(Modifier.width(columnW).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (tight) 6.dp else 10.dp)) {
                EvalBox(review, index, onPick = onIndex, modifier = Modifier.weight(1f))
                StatsBox(review, onBlunder = onIndex)
                Caption(index, pt, if (tight) 30.dp else 36.dp)
                Scrubber(index, last, onIndex)
                PrimaryCta("Open in Analyzer", Modifier.fillMaxWidth(), glyph = Glyph.SCOPE,
                    minHeight = if (tight) 38.dp else 46.dp, cornerRadius = 12.dp) { onAnalyze(index) }
            }
        }
    }
}

@Composable
private fun ReviewBoard(pt: ReviewPosition, flipped: Boolean, modifier: Modifier) {
    BoardCanvas(board = pt.board.toIntArray(), flipped = flipped, modifier = modifier,
        whitePips = pt.pips[0], blackPips = pt.pips[1]) { layout ->
        // The roll that led here, on the centre bar (doubles show four dice).
        if (pt.mover >= 0) {
            val dieSize = with(LocalDensity.current) { (layout.height * 0.11f).toDp() }
            val d = pt.dice
            val values = if (d[0] == d[1]) List(4) { d[0] } else d
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(dieSize * 0.25f)) {
                values.forEach { DieFace(it, dieSize, style = BoardTheme.green.dice) }
            }
        }
    }
}

private val panelFill = Color.Black.copy(alpha = 0.28f)

@Composable
private fun EvalBox(review: CachedReview, index: Int, onPick: (Int) -> Unit, modifier: Modifier) {
    val v = review.points[index].eval
    Column(modifier.fillMaxWidth().background(panelFill, RoundedCornerShape(12.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Eval (${ReviewLabels.side(review.reviewSide)})", style = ThemeFont.caption, color = Palette.muted,
                modifier = Modifier.weight(1f))
            Text(ReviewLabels.eval(v), style = ThemeFont.sans(14.sp, FontWeight.ExtraBold),
                color = if ((v ?: 0f) >= 0f) Palette.evalPos else Palette.evalNeg)
        }
        EvalGraph(review.points.map { it.eval }, index, review.biggestBlunder?.point, onPick,
            Modifier.fillMaxWidth().weight(1f))
    }
}

/**
 * Per-position evals in [-2, +2] with a dashed zero line and the scrubber cursor;
 * the biggest blunder is a ring on the curve. A tap or drag picks the nearest
 * position (a tap near the ring picks the blunder).
 */
@Composable
private fun EvalGraph(values: List<Float?>, current: Int, blunder: Int?, onPick: (Int) -> Unit, modifier: Modifier) {
    val drawn = remember { Animatable(0f) }
    LaunchedEffect(Unit) { drawn.animateTo(1f, tween(720)) }
    val n = maxOf(1, values.size - 1)
    val density = LocalDensity.current
    val slop = with(density) { 18.dp.toPx() }
    fun pick(x: Float, w: Float, y: Float? = null, h: Float = 0f) {
        if (blunder != null && y != null) {
            val bx = blunder.toFloat() / n * w
            val by = values[blunder]?.let { h * (1 - (it.coerceIn(-2f, 2f) + 2) / 4) } ?: (h / 2)
            if (abs(x - bx) <= slop && abs(y - by) <= slop * 1.5f) { onPick(blunder); return }
        }
        onPick((x / w * n).roundToInt().coerceIn(0, values.size - 1))
    }
    Canvas(
        modifier
            .pointerInput(values, blunder) { detectTapGestures { pick(it.x, size.width.toFloat(), it.y, size.height.toFloat()) } }
            .pointerInput(values) { detectHorizontalDragGestures { c, _ -> pick(c.position.x, size.width.toFloat()) } },
    ) {
        val w = size.width
        val h = size.height
        fun x(i: Int) = i.toFloat() / n * w
        fun y(v: Float) = h * (1 - (v.coerceIn(-2f, 2f) + 2) / 4)
        drawRoundRect(Color.Black.copy(alpha = 0.25f), cornerRadius = CornerRadius(6.dp.toPx()))
        drawLine(Color.White.copy(alpha = 0.18f), Offset(0f, h / 2), Offset(w, h / 2), 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
        val path = Path()
        var started = false
        values.forEachIndexed { i, v ->
            if (v == null) { started = false; return@forEachIndexed }
            if (started) path.lineTo(x(i), y(v)) else { path.moveTo(x(i), y(v)); started = true }
        }
        clipRect(right = w * drawn.value) {
            drawPath(path, Palette.accentSoft, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (blunder != null) {
            val c = Offset(x(blunder), values[blunder]?.let { y(it) } ?: (h / 2))
            drawCircle(Palette.evalNeg.copy(alpha = 0.3f), 7.dp.toPx(), c)
            drawCircle(Palette.evalNeg, 7.dp.toPx(), c, style = Stroke(2.dp.toPx()))
        }
        drawLine(Color.White.copy(alpha = 0.55f), Offset(x(current), 0f), Offset(x(current), h), 1.5.dp.toPx())
    }
}

/** Whole-game stats: the dice each side rolled, the computer in your seat, the biggest blunder. */
@Composable
private fun StatsBox(review: CachedReview, onBlunder: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Palette.fillWarm.copy(alpha = 0.06f), RoundedCornerShape(9.dp))
        .padding(vertical = 7.dp, horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        StatLine("Dice rolled — White ${review.diceTotal(black = false)} · Black ${review.diceTotal(black = true)}")
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatLine("Computer in your seat — ")
            val cf = review.counterfactual
            Text(ReviewLabels.counterfactual(cf), style = ThemeFont.micro, maxLines = 1,
                color = when {
                    cf == null || !cf.finished -> Palette.muted
                    cf.reviewedWon -> Palette.winText
                    else -> Palette.evalNeg
                })
        }
        val bb = review.biggestBlunder
        if (bb != null) {
            Row(Modifier.pressable(0.97f) { onBlunder(bb.point) }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).background(Palette.evalNeg, CircleShape))
                Text(ReviewLabels.biggestBlunder(bb.point, bb.delta), style = ThemeFont.micro, color = Palette.accentSoft,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            StatLine("No blunders")
        }
    }
}

@Composable
private fun StatLine(text: String) {
    Text(text, style = ThemeFont.micro, color = Palette.toastInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Caption(index: Int, pt: ReviewPosition, height: androidx.compose.ui.unit.Dp) {
    Column(Modifier.fillMaxWidth().height(height), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(ReviewLabels.move(index, pt), style = ThemeFont.caption, color = Palette.cream, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        ReviewLabels.blunder(pt)?.let { Text(it, style = ThemeFont.micro, color = Palette.accentSoft, maxLines = 1) }
    }
}

@Composable
private fun Scrubber(index: Int, last: Int, onStep: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GhostPill("", glyph = Glyph.CHEVRON_LEFT, disabled = index == 0) { if (index > 0) onStep(index - 1) }
        Slider(
            value = index.toFloat(),
            onValueChange = { v -> v.roundToInt().let { if (it != index) onStep(it) } },
            valueRange = 0f..maxOf(1, last).toFloat(),
            steps = maxOf(0, last - 1),
            modifier = Modifier.weight(1f).height(32.dp),
            colors = SliderDefaults.colors(
                thumbColor = Palette.accentSoft, activeTrackColor = Palette.accentSoft,
                inactiveTrackColor = Palette.fillWarm.copy(alpha = 0.15f),
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
            ),
        )
        GhostPill("", glyph = Glyph.CHEVRON_RIGHT, disabled = index >= last) { if (index < last) onStep(index + 1) }
    }
}
