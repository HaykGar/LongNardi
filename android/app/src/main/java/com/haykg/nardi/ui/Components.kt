package com.haykg.nardi.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** iOS `ThemeFont`: serif (~New York) for titles, the system sans for the rest. */
object ThemeFont {
    fun serif(size: TextUnit, weight: FontWeight = FontWeight.SemiBold) =
        TextStyle(fontFamily = FontFamily.Serif, fontSize = size, fontWeight = weight)
    fun sans(size: TextUnit, weight: FontWeight = FontWeight.Normal) = TextStyle(fontSize = size, fontWeight = weight)

    val wordmark get() = serif(64.sp, FontWeight.Bold)
    val screenTitle get() = serif(22.sp, FontWeight.Bold)
    val cardTitle get() = serif(21.sp, FontWeight.Bold)
    val bodyText get() = sans(14.sp)
    val bodyStrong get() = sans(13.sp, FontWeight.Bold)
    val caption get() = sans(12.sp, FontWeight.SemiBold)
    val buttonLabel get() = sans(15.sp, FontWeight.ExtraBold)
}

/** iOS `RadialBackground`: radius is a fraction of the distance to the farthest corner. */
fun Modifier.radialSurface(s: RadialSurface): Modifier = drawBehind {
    val c = Offset(size.width * s.centerX, size.height * s.centerY)
    val far = max(
        max(hypot(c.x, c.y), hypot(size.width - c.x, c.y)),
        max(hypot(c.x, size.height - c.y), hypot(size.width - c.x, size.height - c.y)),
    )
    drawRect(Brush.radialGradient(listOf(s.inner, s.outer), c, max(1f, far * s.radiusFactor)))
}

/** iOS `PressDepth`: scale on touch-down, spring back on release. */
@Composable
private fun pressScale(source: MutableInteractionSource, scale: Float, enabled: Boolean = true): Float {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed && enabled) scale else 1f, spring(dampingRatio = 0.59f, stiffness = 540f),
        label = "press")
    return s
}

/** A clickable with press depth and no ripple (the iOS controls have none). */
@Composable
fun Modifier.pressable(depth: Float, enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val s = pressScale(source, depth, enabled)
    return this
        .graphicsLayer { scaleX = s; scaleY = s }
        .clickable(source, indication = null, role = Role.Button) { if (enabled) onClick() }
}

/** The SF Symbols the play flow uses, drawn as vectors (no icon font on Android). */
enum class Glyph { GEAR, UNDO, CHECK, PLAY, HOME, CHEVRON_LEFT, FLAG, FLAG_CHECKERED, XMARK }

@Composable
fun GlyphIcon(glyph: Glyph, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawGlyph(glyph, color) }
}

private fun DrawScope.drawGlyph(glyph: Glyph, color: Color) {
    val w = size.width
    val stroke = Stroke(w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (glyph) {
        Glyph.GEAR -> {
            val c = center
            val teeth = 8
            val path = Path()
            for (i in 0 until teeth * 2) {
                val a = Math.PI * i / teeth
                val r = if (i % 2 == 0) w * 0.48f else w * 0.36f
                val a0 = a - Math.PI / teeth / 2
                val a1 = a + Math.PI / teeth / 2
                val p0 = Offset(c.x + r * cos(a0).toFloat(), c.y + r * sin(a0).toFloat())
                val p1 = Offset(c.x + r * cos(a1).toFloat(), c.y + r * sin(a1).toFloat())
                if (i == 0) path.moveTo(p0.x, p0.y) else path.lineTo(p0.x, p0.y)
                path.lineTo(p1.x, p1.y)
            }
            path.close()
            drawPath(path, color)
            drawCircle(Palette.iconButtonBottom, w * 0.15f, c)
        }
        Glyph.UNDO -> {
            // Counter-clockwise arrow: an open arc with the head at its start.
            val r = w * 0.34f
            drawArc(color, startAngle = -60f, sweepAngle = 290f, useCenter = false,
                topLeft = Offset(center.x - r, center.y - r), size = Size(2 * r, 2 * r), style = stroke)
            val a = Math.toRadians(-60.0)
            val tip = Offset(center.x + r * cos(a).toFloat(), center.y + r * sin(a).toFloat())
            val head = Path().apply {
                moveTo(tip.x - w * 0.24f, tip.y - w * 0.02f)
                lineTo(tip.x + w * 0.04f, tip.y - w * 0.04f)
                lineTo(tip.x - w * 0.02f, tip.y + w * 0.24f)
            }
            drawPath(head, color, style = stroke)
        }
        Glyph.CHECK -> {
            val p = Path().apply {
                moveTo(w * 0.16f, w * 0.52f); lineTo(w * 0.40f, w * 0.76f); lineTo(w * 0.86f, w * 0.26f)
            }
            drawPath(p, color, style = Stroke(w * 0.17f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Glyph.PLAY -> {
            val p = Path().apply { moveTo(w * 0.22f, w * 0.12f); lineTo(w * 0.88f, w * 0.5f); lineTo(w * 0.22f, w * 0.88f); close() }
            drawPath(p, color)
        }
        Glyph.HOME -> {
            val p = Path().apply {
                moveTo(w * 0.08f, w * 0.50f); lineTo(w * 0.5f, w * 0.12f); lineTo(w * 0.92f, w * 0.50f)
                moveTo(w * 0.22f, w * 0.40f); lineTo(w * 0.22f, w * 0.88f); lineTo(w * 0.78f, w * 0.88f); lineTo(w * 0.78f, w * 0.40f)
            }
            drawPath(p, color, style = Stroke(w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Glyph.CHEVRON_LEFT -> {
            val p = Path().apply { moveTo(w * 0.66f, w * 0.14f); lineTo(w * 0.30f, w * 0.5f); lineTo(w * 0.66f, w * 0.86f) }
            drawPath(p, color, style = stroke)
        }
        Glyph.FLAG, Glyph.FLAG_CHECKERED -> {
            // A pole with a waving flag (SF Symbols flag.fill / flag.checkered).
            drawLine(color, Offset(w * 0.22f, w * 0.08f), Offset(w * 0.22f, w * 0.94f), w * 0.11f, StrokeCap.Round)
            val flag = Path().apply {
                moveTo(w * 0.24f, w * 0.12f)
                cubicTo(w * 0.45f, w * 0.02f, w * 0.62f, w * 0.24f, w * 0.86f, w * 0.12f)
                lineTo(w * 0.86f, w * 0.56f)
                cubicTo(w * 0.62f, w * 0.68f, w * 0.45f, w * 0.46f, w * 0.24f, w * 0.56f)
                close()
            }
            if (glyph == Glyph.FLAG) {
                drawPath(flag, color)
            } else {
                drawPath(flag, color, style = Stroke(w * 0.07f, join = StrokeJoin.Round))
                for (i in 0..1) drawRect(color, Offset(w * (0.32f + i * 0.26f), w * 0.2f), Size(w * 0.13f, w * 0.14f))
                drawRect(color, Offset(w * 0.45f, w * 0.34f), Size(w * 0.13f, w * 0.14f))
            }
        }
        Glyph.XMARK -> {
            drawLine(color, Offset(w * 0.22f, w * 0.22f), Offset(w * 0.78f, w * 0.78f), w * 0.15f, StrokeCap.Round)
            drawLine(color, Offset(w * 0.78f, w * 0.22f), Offset(w * 0.22f, w * 0.78f), w * 0.15f, StrokeCap.Round)
        }
    }
}

/** Round icon button (iOS `CircleIconButton`): kind .wood, or .resign with [resign]. */
@Composable
fun CircleIconButton(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 40.dp, disabled: Boolean = false,
                     resign: Boolean = false, onClick: () -> Unit) {
    val fill = if (resign) listOf(Palette.resignTop, Palette.resignBottom) else listOf(Palette.iconButtonTop, Palette.iconButtonBottom)
    val edge = if (resign) Color(0x4DFFBEAA) else Palette.strokeWarm.copy(alpha = 0.25f)
    Box(
        modifier
            .size(size)
            .graphicsLayer { alpha = if (disabled) 0.4f else 1f }
            .shadow(3.dp, CircleShape)
            .background(Brush.verticalGradient(fill), CircleShape)
            .border(1.dp, edge, CircleShape)
            .pressable(0.88f, enabled = !disabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(glyph, if (resign) Palette.resignGlyph else Palette.iconGlyph, size * 0.42f)
    }
}

/** Green confirm pill with a check (iOS `ConfirmPillButtonStyle`). */
@Composable
fun ConfirmPill(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(40.dp)
            .shadow(8.dp, CircleShape, ambientColor = Palette.confirmTop, spotColor = Palette.confirmTop)
            .background(Brush.verticalGradient(listOf(Palette.confirmTop, Palette.confirmBottom)), CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
            .pressable(0.95f, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(Glyph.CHECK, Color.White, 18.dp)
    }
}

/** Dark ghost pill (iOS `GhostPillButtonStyle`). */
@Composable
fun GhostPill(text: String, modifier: Modifier = Modifier, glyph: Glyph? = null, onClick: () -> Unit) {
    Row(
        modifier
            .background(Palette.fillWarm.copy(alpha = 0.07f), CircleShape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), CircleShape)
            .pressable(0.965f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        glyph?.let { GlyphIcon(it, Palette.buttonInk, 13.dp) }
        Text(text, style = ThemeFont.bodyStrong, color = Palette.buttonInk, maxLines = 1)
    }
}

/** Orange gradient CTA (iOS `PrimaryCTAButtonStyle`). */
@Composable
fun PrimaryCta(text: String, modifier: Modifier = Modifier, glyph: Glyph? = null, minHeight: Dp = 48.dp,
               cornerRadius: Dp = 14.dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(cornerRadius)
    Row(
        modifier
            .defaultMinSize(minHeight = minHeight)
            .shadow(8.dp, shape)
            .background(Brush.verticalGradient(listOf(Palette.accentTop, Palette.accentBottom)), shape)
            .pressable(0.95f, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        glyph?.let { GlyphIcon(it, Color.White, 14.dp); Spacer(Modifier.width(8.dp)) }
        Text(text, style = ThemeFont.buttonLabel, color = Color.White, maxLines = 1)
    }
}

/** Uppercase tracked caption (iOS `SectionLabel`). */
@Composable
fun SectionLabel(text: String, color: Color = Palette.sectionLabel) {
    Text(text.uppercase(), style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 1.2.sp),
        color = color)
}

/** On-dark segmented chips (iOS `SegmentedChips`, context .onDark). */
@Composable
fun <T> SegmentedChips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        for (opt in options) {
            val on = opt == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .weight(1f)
                    .then(if (on) Modifier.shadow(5.dp, shape) else Modifier)
                    .background(
                        if (on) Brush.linearGradient(listOf(Palette.woodFrameTop, Palette.woodFrameBottom))
                        else Brush.linearGradient(listOf(Palette.fillWarm.copy(alpha = 0.08f), Palette.fillWarm.copy(alpha = 0.08f))),
                        shape,
                    )
                    .then(if (!on) Modifier.border(1.dp, Palette.strokeWarm.copy(alpha = 0.2f), shape) else Modifier)
                    .pressable(0.93f) { onSelect(opt) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(opt), style = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
                    color = if (on) Color(0xFFF5ECD6) else Palette.toastInk, maxLines = 1)
            }
        }
    }
}

/** Which of the 9 grid cells (row-major) are lit for a die face 1..6 (iOS `dicePips`). */
fun dicePips(value: Int): BooleanArray = when (value) {
    1 -> booleanArrayOf(false, false, false, false, true, false, false, false, false)
    2 -> booleanArrayOf(true, false, false, false, false, false, false, false, true)
    3 -> booleanArrayOf(true, false, false, false, true, false, false, false, true)
    4 -> booleanArrayOf(true, false, true, false, false, false, true, false, true)
    5 -> booleanArrayOf(true, false, true, false, true, false, true, false, true)
    6 -> booleanArrayOf(true, false, true, true, false, true, true, false, true)
    else -> BooleanArray(9)
}

private val greyscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/**
 * One die (iOS `DieFace`): 3x3 pip grid, amber ring on the die tried first
 * ([primary]), greyed when it has no legal start ([disabled]).
 */
@Composable
fun DieFace(value: Int, size: Dp, modifier: Modifier = Modifier, style: DiceStyle = DiceStyle.classic,
            primary: Boolean = false, disabled: Boolean = false, onClick: (() -> Unit)? = null) {
    val m = if (onClick != null) modifier.pressable(0.90f, onClick = onClick) else modifier
    Canvas(m.size(size).graphicsLayer { alpha = if (disabled) 0.4f else 1f }) {
        val s = this.size.width
        val r = CornerRadius(s * 0.2f)
        drawRoundRect(Color.Black.copy(alpha = 0.4f), Offset(0f, s * 0.03f), this.size, r)
        drawRoundRect(Brush.linearGradient(listOf(style.faceTop, style.faceBottom), Offset.Zero, Offset(s, s)),
            cornerRadius = r, colorFilter = if (disabled) greyscale else null)
        drawRoundRect(style.border, cornerRadius = r, style = Stroke(1.dp.toPx()))
        val pad = s * 0.16f
        val cell = (s - 2 * pad) / 3
        val pips = dicePips(value)
        for (i in 0 until 9) if (pips[i]) {
            drawCircle(style.pip, s * 0.075f, Offset(pad + (i % 3 + 0.5f) * cell, pad + (i / 3 + 0.5f) * cell))
        }
        if (primary) drawRoundRect(Palette.dieRing, cornerRadius = r, style = Stroke(2.5.dp.toPx()))
    }
}
