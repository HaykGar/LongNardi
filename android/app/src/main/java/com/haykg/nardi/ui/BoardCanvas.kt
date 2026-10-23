package com.haykg.nardi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.haykg.nardi.game.Flight
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/** Board aspect ratio (width / height), as on iOS. */
const val BOARD_ASPECT = 1.95f

/**
 * The landscape board, drawn from engine values only: [board] (24 cells,
 * +white / -black), pip counts and the start mask. Geometry mirrors iOS
 * `BoardCanvas` (see [BoardLayout]). Fits the largest 1.95:1 rect into the space it
 * is given, centred, so it never overflows into neighbouring controls.
 *
 * [onTap] gets the engine point under a tap (null = not interactive). With
 * [shortTap] slots only take taps on their outer part, so the [overlay] controls
 * (dice, Undo, Confirm) in the centre band don't compete with the points.
 *
 * [flight] is a checker sliding between points (or off to its tray) over
 * [flightMs]; [board] already has it lifted off its source (iOS FlightView).
 *
 * [onLongPress] gets the point under a long press (the analyzer's editor removes a
 * checker). [off] overrides the borne-off counts {white, black} that the trays and
 * "Off n/15" badges show (the editor: only a colour in its endgame has any off);
 * by default they are 15 minus each colour's checkers on [board].
 */
@Composable
fun BoardCanvas(
    board: IntArray,
    flipped: Boolean,
    modifier: Modifier = Modifier,
    whitePips: Int = 0,
    blackPips: Int = 0,
    startMask: Int = 0,
    shortTap: Boolean = false,
    onTap: ((Cell) -> Unit)? = null,
    flight: Flight? = null,
    flightMs: Int = 300,
    onLongPress: ((Cell) -> Unit)? = null,
    off: IntArray? = null,
    overlay: @Composable BoxScope.(BoardLayout) -> Unit = {},
) {
    val measurer = rememberTextMeasurer()
    val progress = remember { Animatable(1f) }
    // The flight [progress] belongs to. Effects run after the frame that first shows a
    // new flight is drawn, so until its effect has reset [progress] that frame would
    // inherit the previous hop's finished value and draw the checker at its destination.
    var animating by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(flight?.id) {
        if (flight == null) return@LaunchedEffect
        progress.snapTo(0f)
        animating = flight.id
        progress.animateTo(1f, tween(flightMs, easing = TRAVEL))
    }
    val tap = rememberUpdatedState(onTap)
    val longPress = rememberUpdatedState(onLongPress)
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        var w = maxWidth
        var h = w / BOARD_ASPECT
        if (h > maxHeight) {
            h = maxHeight
            w = h * BOARD_ASPECT
        }
        val density = LocalDensity.current
        val layout = remember(w, h, density) {
            with(density) { BoardLayout(w.toPx(), h.toPx(), density.density) }
        }
        Box(Modifier.size(w, h)) {
            Canvas(
                Modifier
                    .size(w, h)
                    .pointerInput(flipped, shortTap, layout, onLongPress != null) {
                        // Only a board that takes long presses tells them apart from taps.
                        detectTapGestures(
                            onLongPress = if (onLongPress == null) null else { p ->
                                longPress.value?.let { f -> layout.hit(p.x, p.y, flipped, shortTap)?.let(f) }
                            },
                        ) { p ->
                            val f = tap.value ?: return@detectTapGestures
                            layout.hit(p.x, p.y, flipped, shortTap)?.let(f)
                        }
                    },
            ) {
                drawBoard(layout, board, flipped, whitePips, blackPips, startMask, measurer, flight, off)
                flight?.let { drawFlight(layout, it, board, flipped, if (animating == it.id) progress.value else 0f) }
            }
            overlay(layout)
        }
    }
}

private fun DrawScope.drawBoard(
    l: BoardLayout,
    board: IntArray,
    flipped: Boolean,
    whitePips: Int,
    blackPips: Int,
    startMask: Int,
    measurer: TextMeasurer,
    flight: Flight?,
    off: IntArray?,
) {
    val W = size.width
    val H = size.height
    val pt = l.pt

    // Frame
    val frameR = CornerRadius(W * 0.024f)
    drawRoundRect(Brush.linearGradient(listOf(Palette.woodFrameTop, Palette.woodFrameBottom), Offset.Zero, Offset(W, H)),
        cornerRadius = frameR)
    drawRoundRect(Color.Black.copy(alpha = 0.28f), cornerRadius = frameR, style = Stroke(2 * pt))

    // Perspective player is white iff not flipped; their tray is on the right.
    val (whiteOff, blackOff) = off?.let { it[0] to it[1] } ?: offCounts(board, flight)
    drawTray(l.trayRect(right = false), if (flipped) whiteOff else blackOff, white = flipped, pt)
    drawLeaf(l, rightHalf = false, board, flipped, startMask, measurer)
    drawCenterBar(l.centerBarRect(), pt)
    drawLeaf(l, rightHalf = true, board, flipped, startMask, measurer)
    drawTray(l.trayRect(right = true), if (flipped) blackOff else whiteOff, white = !flipped, pt)

    // Pip badges over the centre bar: opponent on top, perspective player below.
    if (whitePips > 0 || blackPips > 0) {
        val oppPip = if (flipped) whitePips else blackPips
        val perspPip = if (flipped) blackPips else whitePips
        drawPipBadge(oppPip, Offset(W / 2, H * 0.135f), H * 0.032f, pt, measurer)
        drawPipBadge(perspPip, Offset(W / 2, H * 0.865f), H * 0.032f, pt, measurer)
    }

    // "Off n/15" once a side has started bearing off: opponent top-left, perspective bottom-right.
    val perspOff = if (flipped) blackOff else whiteOff
    val oppOff = if (flipped) whiteOff else blackOff
    if (oppOff > 0) drawOffBadge(oppOff, W * 0.022f, topLeft = true, pt, measurer)
    if (perspOff > 0) drawOffBadge(perspOff, W * 0.022f, topLeft = false, pt, measurer)
}

/**
 * Borne-off counts (white, black). A checker in [flight] is on no point but not
 * in its tray either, so it is not counted as off.
 */
private fun offCounts(board: IntArray, flight: Flight?): Pair<Int, Int> {
    val whiteOff = 15 - board.filter { it > 0 }.sum() - if (flight?.white == true) 1 else 0
    val blackOff = 15 + board.filter { it < 0 }.sum() - if (flight?.white == false) 1 else 0
    return whiteOff to blackOff
}

/** iOS `Motion.travel`: timingCurve(0.32, 0.08, 0.18, 1). */
private val TRAVEL = CubicBezierEasing(0.32f, 0.08f, 0.18f, 1f)

/**
 * The sliding checker at progress [t] (iOS FlightPath): straight from slot to
 * slot with an arc lift and a slight grow at mid-flight, fading out into the tray
 * when borne off. Source and destination counts are exactly the moving checker's
 * slot, because [board] has it lifted and not yet landed.
 */
private fun DrawScope.drawFlight(l: BoardLayout, f: Flight, board: IntArray, flipped: Boolean, t: Float) {
    val d = l.checkerDiameter
    fun slot(c: Cell) = l.slotCenter(c, flipped, kotlin.math.abs(board[c.index]))
    val known = f.from ?: f.to ?: return
    val (whiteOff, blackOff) = offCounts(board, f)
    val right = l.isRightHalf(known, flipped)
    // The right tray is the perspective player's (white unless flipped).
    val trayCount = if (right == !flipped) whiteOff else blackOff
    val off = l.trayPoint(right, trayCount)
    val start = f.from?.let(::slot) ?: off
    val end = f.to?.let(::slot) ?: off
    val dist = hypot(end.x - start.x, end.y - start.y)
    val lift = minOf(dist * 0.22f, d * 1.1f)
    val arc = sin(PI * t).toFloat()
    val alpha = when {
        f.to == null -> 1 - maxOf(0f, (t - 0.6f) / 0.4f)
        f.from == null -> minOf(1f, t / 0.4f)
        else -> 1f
    }
    val c = Offset(start.x + (end.x - start.x) * t, start.y + (end.y - start.y) * t - lift * arc)
    drawCircle(Color.Black.copy(alpha = 0.3f * arc * alpha), d / 2 * (1 + 0.12f * arc), c + Offset(0f, (2 + 5 * arc) * l.pt))
    drawChecker(c, d * (1 + 0.12f * arc), f.white, alpha)
}

private fun DrawScope.drawLeaf(
    l: BoardLayout, rightHalf: Boolean, board: IntArray, flipped: Boolean, startMask: Int, measurer: TextMeasurer,
) {
    val r = l.leafRect(rightHalf)
    val pt = l.pt
    val radius = CornerRadius(5 * pt)
    drawRoundRect(Brush.verticalGradient(listOf(Palette.leafTop, Palette.leafBottom), r.top, r.bottom),
        r.topLeft, r.size, radius)
    for (vRow in 0..1) for (i in 0..5) {
        val vCol = (if (rightHalf) 6 else 0) + i
        val cell = l.cellRect(vRow, vCol)
        val engine = BoardMap.engine(Cell(vRow, vCol), flipped)
        val v = board.getOrElse(engine.index) { 0 }
        drawPoint(cell, downward = vRow == 0, cream = vCol % 2 == 0)
        drawCheckerColumn(cell, kotlin.math.abs(v), white = v > 0, downward = vRow == 0, pt, measurer)
        if ((startMask shr engine.index) and 1 == 1) drawStartDot(cell, kotlin.math.abs(v), downward = vRow == 0, pt)
    }
    drawRoundRect(Color.Black.copy(alpha = 0.35f), r.topLeft, r.size, radius, style = Stroke(1 * pt))
}

/** Triangular point: base on the outer edge, apex toward the board centre. */
private fun DrawScope.drawPoint(r: Rect, downward: Boolean, cream: Boolean) {
    val inset = r.width * 0.08f
    val path = Path().apply {
        if (downward) {
            moveTo(r.left + inset, r.top); lineTo(r.right - inset, r.top)
            lineTo(r.center.x, r.top + r.height * 0.9f)
        } else {
            moveTo(r.left + inset, r.bottom); lineTo(r.right - inset, r.bottom)
            lineTo(r.center.x, r.bottom - r.height * 0.9f)
        }
        close()
    }
    val c = if (cream) Palette.pointCream else Palette.pointDark
    drawPath(path, Brush.verticalGradient(listOf(c, c.copy(alpha = 0.72f)), r.top, r.bottom), alpha = 0.92f)
}

private fun DrawScope.drawCheckerColumn(
    r: Rect, count: Int, white: Boolean, downward: Boolean, pt: Float, measurer: TextMeasurer,
) {
    if (count <= 0) return
    val d = BoardMap.checkerDiameter(r.width, r.height)
    val inset = BoardMap.STACK_INSET * pt
    val step = BoardMap.stackStep(d, r.height)
    val shown = minOf(count, BoardMap.MAX_SHOWN)
    val baseY = if (downward) r.top + d / 2 + inset else r.bottom - d / 2 - inset
    for (k in 0 until shown) {
        val cy = if (downward) baseY + k * step else baseY - k * step
        val c = Offset(r.center.x, cy)
        drawChecker(c, d, white)
        // The count sits on the top checker (nearest the board centre).
        if (k == shown - 1 && count > BoardMap.MAX_SHOWN) {
            val ink = if (white) Palette.whiteCheckerCountInk else Palette.blackCheckerCountInk
            drawCentredText("$count", c, d * 0.42f, ink, measurer)
        }
    }
}

private fun DrawScope.drawChecker(c: Offset, d: Float, white: Boolean, alpha: Float = 1f) {
    val stops = if (white) Palette.whiteCheckerStops else Palette.blackCheckerStops
    // Soft drop shadow
    drawCircle(Color.Black.copy(alpha = 0.3f), d / 2, c + Offset(0f, d * 0.04f), alpha = alpha)
    drawCircle(
        Brush.radialGradient(0f to stops[0], 0.66f to stops[1], 1f to stops[2],
            center = Offset(c.x - d / 2 + d * 0.36f, c.y - d / 2 + d * 0.30f), radius = d * 0.72f),
        d / 2, c, alpha = alpha,
    )
    drawCircle(if (white) Palette.whiteCheckerRing else Palette.blackCheckerRing, d / 2, c,
        style = Stroke(maxOf(1f, d * 0.07f)), alpha = alpha)
    drawCircle(if (white) Palette.whiteCheckerInner else Palette.blackCheckerInner, d / 2 - d * 0.17f, c,
        style = Stroke(maxOf(0.5f, d * 0.03f)), alpha = alpha)
}

/** Green dot just past the stack's outermost checker on a legal start point. */
private fun DrawScope.drawStartDot(r: Rect, count: Int, downward: Boolean, pt: Float) {
    val dot = r.width * 0.28f
    val d = BoardMap.checkerDiameter(r.width, r.height)
    val shown = maxOf(1, minOf(count, BoardMap.MAX_SHOWN))
    val reach = BoardMap.STACK_INSET * pt + d + (shown - 1) * BoardMap.stackStep(d, r.height) + dot / 2 + 1 * pt
    val edge = minOf(reach, r.height - dot / 2)
    val c = Offset(r.center.x, if (downward) r.top + edge else r.bottom - edge)
    drawCircle(Color.Black.copy(alpha = 0.5f), dot / 2, c + Offset(0f, 0.5f * pt))
    drawCircle(Brush.radialGradient(Palette.startDotStops, Offset(c.x - dot * 0.15f, c.y - dot * 0.2f), dot * 0.6f), dot / 2, c)
    drawCircle(Color.White.copy(alpha = 0.85f), dot / 2, c, style = Stroke(1 * pt))
}

private fun DrawScope.drawTray(r: Rect, count: Int, white: Boolean, pt: Float) {
    val radius = CornerRadius(5 * pt)
    drawRoundRect(Brush.verticalGradient(listOf(Palette.trayTop, Palette.trayBottom), r.top, r.bottom),
        r.topLeft, r.size, radius)
    drawRoundRect(Color.Black.copy(alpha = 0.5f), r.topLeft, r.size, radius, style = Stroke(1 * pt))
    // Borne-off chips stack up from the bottom.
    val chipH = maxOf(3 * pt, r.height * 0.028f)
    val gap = r.height * 0.006f
    val chipW = r.width * 0.62f
    val top = if (white) Palette.trayChipWhiteTop else Palette.trayChipBlackTop
    val bottom = if (white) Palette.trayChipWhiteBottom else Palette.trayChipBlackBottom
    val edge = (if (white) Palette.trayChipWhiteEdge else Palette.trayChipBlackEdge).copy(alpha = 0.8f)
    for (i in 0 until count.coerceIn(0, 15)) {
        val y = r.bottom - r.height * 0.03f - (i + 1) * chipH - i * gap
        val tl = Offset(r.center.x - chipW / 2, y)
        drawRoundRect(Brush.verticalGradient(listOf(top, bottom), y, y + chipH), tl, Size(chipW, chipH), CornerRadius(2 * pt))
        drawRoundRect(edge, tl, Size(chipW, chipH), CornerRadius(2 * pt), style = Stroke(0.5f * pt))
    }
}

private fun DrawScope.drawCenterBar(r: Rect, pt: Float) {
    val radius = CornerRadius(4 * pt)
    drawRoundRect(Brush.verticalGradient(listOf(Palette.centerBarTop, Palette.centerBarBottom), r.top, r.bottom),
        r.topLeft, r.size, radius)
    drawRoundRect(Color.Black.copy(alpha = 0.55f), r.topLeft, r.size, radius, style = Stroke(1 * pt))
    val pinW = r.width * 0.55f
    val pinH = r.height * 0.075f
    val gap = r.height * 0.05f
    for (k in 0..1) {
        val top = r.center.y - pinH - gap / 2 + k * (pinH + gap)
        drawRoundRect(Brush.verticalGradient(listOf(Palette.gutterPinTop, Palette.gutterPinBottom), top, top + pinH),
            Offset(r.center.x - pinW / 2, top), Size(pinW, pinH), CornerRadius(2 * pt))
    }
}

private fun DrawScope.drawPipBadge(count: Int, c: Offset, fontPx: Float, pt: Float, measurer: TextMeasurer) {
    val layout = measurer.measure("$count", TextStyle(fontSize = (fontPx / pt / fontScale).sp, fontWeight = FontWeight.Black,
        color = Palette.pipBadgeInk))
    val padX = fontPx * 0.45f
    val padY = fontPx * 0.18f
    val bw = layout.size.width + 2 * padX
    val bh = layout.size.height + 2 * padY
    val tl = Offset(c.x - bw / 2, c.y - bh / 2)
    drawRoundRect(Brush.verticalGradient(listOf(Palette.pipBadgeTop, Palette.pipBadgeBottom), tl.y, tl.y + bh),
        tl, Size(bw, bh), CornerRadius(bh / 2))
    drawRoundRect(Color.Black.copy(alpha = 0.25f), tl, Size(bw, bh), CornerRadius(bh / 2), style = Stroke(0.5f * pt))
    drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
}

/** iOS `OffBadge`: "Off n/15" in a dark capsule, inset from a board corner. */
private fun DrawScope.drawOffBadge(count: Int, inset: Float, topLeft: Boolean, pt: Float, measurer: TextMeasurer) {
    val layout = measurer.measure("Off $count/15", TextStyle(fontSize = (11f / fontScale).sp,
        fontWeight = FontWeight.Black, color = Palette.overlayBadge))
    val bw = layout.size.width + 16 * pt
    val bh = layout.size.height + 6 * pt
    val tl = if (topLeft) Offset(inset, inset) else Offset(size.width - inset - bw, size.height - inset - bh)
    drawRoundRect(Color.Black.copy(alpha = 0.55f), tl, Size(bw, bh), CornerRadius(bh / 2))
    drawText(layout, topLeft = Offset(tl.x + 8 * pt, tl.y + 3 * pt))
}

private fun DrawScope.drawCentredText(text: String, c: Offset, fontPx: Float, color: Color, measurer: TextMeasurer) {
    val layout = measurer.measure(text, TextStyle(fontSize = (fontPx / density / fontScale).sp,
        fontWeight = FontWeight.Bold, color = color))
    drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
}
