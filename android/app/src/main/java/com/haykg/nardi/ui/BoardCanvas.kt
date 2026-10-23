package com.haykg.nardi.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.LocalDensity

/** Board aspect ratio (width / height), as on iOS. */
const val BOARD_ASPECT = 1.95f

/**
 * The landscape board, drawn from engine values only: [board] (24 cells,
 * +white / -black), pip counts and the start mask. Geometry mirrors iOS
 * `BoardCanvas`: [tray · left leaf · centre bar · right leaf · tray], each leaf a
 * top row of 6 points over a bottom row of 6. Fits the largest 1.95:1 rect into
 * the space it is given, centred, so it never overflows into neighbouring controls.
 */
@Composable
fun BoardCanvas(
    board: IntArray,
    flipped: Boolean,
    modifier: Modifier = Modifier,
    whitePips: Int = 0,
    blackPips: Int = 0,
    startMask: Int = 0,
) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        var w = maxWidth
        var h = w / BOARD_ASPECT
        if (h > maxHeight) {
            h = maxHeight
            w = h * BOARD_ASPECT
        }
        Box(Modifier.size(w, h)) {
            val density = LocalDensity.current.density
            Canvas(Modifier.size(w, h)) {
                drawBoard(board, flipped, whitePips, blackPips, startMask, density, measurer)
            }
        }
    }
}

private fun DrawScope.drawBoard(
    board: IntArray,
    flipped: Boolean,
    whitePips: Int,
    blackPips: Int,
    startMask: Int,
    pt: Float, // px per iOS point
    measurer: TextMeasurer,
) {
    val W = size.width
    val H = size.height
    val framePad = W * 0.013f
    val trayW = W * 0.040f
    val leafGap = W * 0.009f
    val gutterW = W * 0.034f

    // Frame
    val frameR = CornerRadius(W * 0.024f)
    drawRoundRect(Brush.linearGradient(listOf(Palette.woodFrameTop, Palette.woodFrameBottom), Offset.Zero, Offset(W, H)),
        cornerRadius = frameR)
    drawRoundRect(Color.Black.copy(alpha = 0.28f), cornerRadius = frameR, style = Stroke(2 * pt))

    val innerH = H - 2 * framePad
    val leafW = (W - 2 * framePad - 2 * trayW - gutterW - 4 * leafGap) / 2
    var x = framePad
    val y = framePad

    // Perspective player is white iff not flipped; their tray is on the right.
    val whiteOff = 15 - board.filter { it > 0 }.sum()
    val blackOff = 15 + board.filter { it < 0 }.sum()
    drawTray(Rect(x, y, x + trayW, y + innerH), if (flipped) whiteOff else blackOff, white = flipped, pt)
    x += trayW + leafGap
    drawLeaf(Rect(x, y, x + leafW, y + innerH), rightHalf = false, board, flipped, startMask, pt, measurer)
    x += leafW + leafGap
    drawCenterBar(Rect(x, y, x + gutterW, y + innerH), pt)
    x += gutterW + leafGap
    drawLeaf(Rect(x, y, x + leafW, y + innerH), rightHalf = true, board, flipped, startMask, pt, measurer)
    x += leafW + leafGap
    drawTray(Rect(x, y, x + trayW, y + innerH), if (flipped) blackOff else whiteOff, white = !flipped, pt)

    // Pip badges over the centre bar: opponent on top, perspective player below.
    if (whitePips > 0 || blackPips > 0) {
        val oppPip = if (flipped) whitePips else blackPips
        val perspPip = if (flipped) blackPips else whitePips
        drawPipBadge(oppPip, Offset(W / 2, H * 0.135f), H * 0.032f, pt, measurer)
        drawPipBadge(perspPip, Offset(W / 2, H * 0.865f), H * 0.032f, pt, measurer)
    }
}

private fun DrawScope.drawLeaf(
    r: Rect, rightHalf: Boolean, board: IntArray, flipped: Boolean, startMask: Int, pt: Float, measurer: TextMeasurer,
) {
    val radius = CornerRadius(5 * pt)
    drawRoundRect(Brush.verticalGradient(listOf(Palette.leafTop, Palette.leafBottom), r.top, r.bottom),
        r.topLeft, r.size, radius)
    val padX = 2 * pt
    val spacing = 1 * pt
    val cellW = (r.width - 2 * padX - 5 * spacing) / 6
    val cellH = r.height / 2
    for (vRow in 0..1) for (i in 0..5) {
        val vCol = (if (rightHalf) 6 else 0) + i
        val cell = Rect(Offset(r.left + padX + i * (cellW + spacing), r.top + vRow * cellH), Size(cellW, cellH))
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

private fun DrawScope.drawChecker(c: Offset, d: Float, white: Boolean) {
    val stops = if (white) Palette.whiteCheckerStops else Palette.blackCheckerStops
    // Soft drop shadow
    drawCircle(Color.Black.copy(alpha = 0.3f), d / 2, c + Offset(0f, d * 0.04f))
    drawCircle(
        Brush.radialGradient(0f to stops[0], 0.66f to stops[1], 1f to stops[2],
            center = Offset(c.x - d / 2 + d * 0.36f, c.y - d / 2 + d * 0.30f), radius = d * 0.72f),
        d / 2, c,
    )
    drawCircle(if (white) Palette.whiteCheckerRing else Palette.blackCheckerRing, d / 2, c,
        style = Stroke(maxOf(1f, d * 0.07f)))
    drawCircle(if (white) Palette.whiteCheckerInner else Palette.blackCheckerInner, d / 2 - d * 0.17f, c,
        style = Stroke(maxOf(0.5f, d * 0.03f)))
}

/** Green dot just past the stack's outermost checker on a legal start point. */
private fun DrawScope.drawStartDot(r: Rect, count: Int, downward: Boolean, pt: Float) {
    val dot = r.width * 0.28f
    val d = BoardMap.checkerDiameter(r.width, r.height)
    val shown = maxOf(1, minOf(count, BoardMap.MAX_SHOWN))
    val reach = BoardMap.STACK_INSET * pt + d + (shown - 1) * BoardMap.stackStep(d, r.height) + dot / 2 + 1 * pt
    val edge = minOf(reach, r.height - dot / 2)
    val c = Offset(r.center.x, if (downward) r.top + edge else r.bottom - edge)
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
    for (i in 0 until count.coerceIn(0, 15)) {
        val top = r.bottom - r.height * 0.03f - (i + 1) * chipH - i * gap
        drawRoundRect(if (white) Color(0xFFFCF5E2) else Color(0xFF3A2A1C),
            Offset(r.center.x - chipW / 2, top), Size(chipW, chipH), CornerRadius(2 * pt))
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
    val padX = 6 * pt
    val padY = 2 * pt
    val bw = layout.size.width + 2 * padX
    val bh = layout.size.height + 2 * padY
    val tl = Offset(c.x - bw / 2, c.y - bh / 2)
    drawRoundRect(Brush.verticalGradient(listOf(Palette.pipBadgeTop, Palette.pipBadgeBottom), tl.y, tl.y + bh),
        tl, Size(bw, bh), CornerRadius(bh / 2))
    drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
}

private fun DrawScope.drawCentredText(text: String, c: Offset, fontPx: Float, color: Color, measurer: TextMeasurer) {
    val layout = measurer.measure(text, TextStyle(fontSize = (fontPx / density / fontScale).sp,
        fontWeight = FontWeight.Bold, color = color))
    drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
}
