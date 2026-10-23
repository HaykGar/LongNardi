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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
    val micro get() = sans(11.sp, FontWeight.SemiBold)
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
enum class Glyph { GEAR, UNDO, CHECK, PLAY, HOME, CHEVRON_LEFT, CHEVRON_RIGHT, FLAG, FLAG_CHECKERED, BOLT, SPARKLES, XMARK, LIST, TRASH, STAR, CLOCK, CHART, SCOPE, MINUS, PLUS, SHUFFLE }

/** [hole] fills the gear's centre (the button colour behind it). */
@Composable
fun GlyphIcon(glyph: Glyph, color: Color, size: Dp, modifier: Modifier = Modifier, hole: Color = Palette.iconButtonBottom) {
    Canvas(modifier.size(size)) { drawGlyph(glyph, color, hole) }
}

private fun DrawScope.drawGlyph(glyph: Glyph, color: Color, hole: Color) {
    val w = size.width
    val stroke = Stroke(w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (glyph) {
        Glyph.FLAG, Glyph.FLAG_CHECKERED -> {
            drawLine(color, Offset(w * 0.22f, w * 0.08f), Offset(w * 0.22f, w * 0.94f), w * 0.12f, StrokeCap.Round)
            val flag = Path().apply {
                moveTo(w * 0.22f, w * 0.12f)
                cubicTo(w * 0.45f, w * 0.02f, w * 0.6f, w * 0.22f, w * 0.88f, w * 0.12f)
                lineTo(w * 0.88f, w * 0.56f)
                cubicTo(w * 0.6f, w * 0.66f, w * 0.45f, w * 0.46f, w * 0.22f, w * 0.56f)
                close()
            }
            if (glyph == Glyph.FLAG) drawPath(flag, color, style = Stroke(w * 0.1f, join = StrokeJoin.Round))
            else {
                drawPath(flag, color)
                val sq = w * 0.13f
                for (r in 0..2) for (c in 0..4) if ((r + c) % 2 == 1) {
                    drawRect(hole, Offset(w * 0.24f + c * sq, w * 0.14f + r * sq), Size(sq, sq))
                }
            }
        }
        Glyph.XMARK -> {
            drawLine(color, Offset(w * 0.22f, w * 0.22f), Offset(w * 0.78f, w * 0.78f), w * 0.15f, StrokeCap.Round)
            drawLine(color, Offset(w * 0.78f, w * 0.22f), Offset(w * 0.22f, w * 0.78f), w * 0.15f, StrokeCap.Round)
        }
        Glyph.BOLT -> {
            val p = Path().apply {
                moveTo(w * 0.58f, w * 0.04f); lineTo(w * 0.18f, w * 0.56f); lineTo(w * 0.48f, w * 0.56f)
                lineTo(w * 0.40f, w * 0.96f); lineTo(w * 0.82f, w * 0.42f); lineTo(w * 0.52f, w * 0.42f); close()
            }
            drawPath(p, color)
        }
        Glyph.SPARKLES -> {
            fun star(cx: Float, cy: Float, r: Float) {
                val p = Path().apply {
                    moveTo(cx, cy - r)
                    quadraticTo(cx, cy, cx + r, cy); quadraticTo(cx, cy, cx, cy + r)
                    quadraticTo(cx, cy, cx - r, cy); quadraticTo(cx, cy, cx, cy - r); close()
                }
                drawPath(p, color)
            }
            star(w * 0.42f, w * 0.58f, w * 0.38f)
            star(w * 0.80f, w * 0.20f, w * 0.18f)
        }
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
            drawCircle(hole, w * 0.15f, c)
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
        Glyph.CHEVRON_RIGHT -> {
            val p = Path().apply { moveTo(w * 0.34f, w * 0.14f); lineTo(w * 0.70f, w * 0.5f); lineTo(w * 0.34f, w * 0.86f) }
            drawPath(p, color, style = stroke)
        }
        Glyph.LIST -> {
            // SF "list.bullet": three dots, three bars.
            for (i in 0..2) {
                val y = w * (0.22f + i * 0.28f)
                drawCircle(color, w * 0.07f, Offset(w * 0.12f, y))
                drawLine(color, Offset(w * 0.34f, y), Offset(w * 0.92f, y), w * 0.11f, StrokeCap.Round)
            }
        }
        Glyph.TRASH -> {
            val s = Stroke(w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawLine(color, Offset(w * 0.12f, w * 0.24f), Offset(w * 0.88f, w * 0.24f), w * 0.1f, StrokeCap.Round)
            val lid = Path().apply {
                moveTo(w * 0.36f, w * 0.22f); lineTo(w * 0.38f, w * 0.08f); lineTo(w * 0.62f, w * 0.08f); lineTo(w * 0.64f, w * 0.22f)
            }
            drawPath(lid, color, style = s)
            val can = Path().apply {
                moveTo(w * 0.22f, w * 0.32f); lineTo(w * 0.28f, w * 0.92f); lineTo(w * 0.72f, w * 0.92f); lineTo(w * 0.78f, w * 0.32f)
            }
            drawPath(can, color, style = s)
            drawLine(color, Offset(w * 0.42f, w * 0.44f), Offset(w * 0.43f, w * 0.78f), w * 0.08f, StrokeCap.Round)
            drawLine(color, Offset(w * 0.58f, w * 0.44f), Offset(w * 0.57f, w * 0.78f), w * 0.08f, StrokeCap.Round)
        }
        Glyph.STAR -> {
            val p = Path()
            for (i in 0 until 10) {
                val a = -Math.PI / 2 + Math.PI * i / 5
                val r = if (i % 2 == 0) w * 0.5f else w * 0.21f
                val x = center.x + r * cos(a).toFloat()
                val y = center.y + w * 0.04f + r * sin(a).toFloat()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
            drawPath(p, color)
        }
        Glyph.CHART -> {
            // SF "chart.bar.doc.horizontal": a page with horizontal bars.
            val s = w * 0.08f
            drawRoundRect(color, Offset(w * 0.14f, w * 0.04f), Size(w * 0.72f, w * 0.92f), CornerRadius(w * 0.1f),
                style = Stroke(s))
            for ((i, len) in listOf(0.40f, 0.28f, 0.34f).withIndex()) {
                val y = w * (0.32f + i * 0.2f)
                drawLine(color, Offset(w * 0.30f, y), Offset(w * (0.30f + len), y), w * 0.1f, StrokeCap.Round)
            }
        }
        Glyph.SCOPE -> {
            // SF "scope": a ring with four ticks and a centre dot.
            val s = w * 0.09f
            drawCircle(color, w * 0.34f, center, style = Stroke(s))
            drawCircle(color, w * 0.07f, center)
            for ((a, b) in listOf(Offset(0.5f, 0.02f) to Offset(0.5f, 0.24f), Offset(0.5f, 0.76f) to Offset(0.5f, 0.98f),
                    Offset(0.02f, 0.5f) to Offset(0.24f, 0.5f), Offset(0.76f, 0.5f) to Offset(0.98f, 0.5f))) {
                drawLine(color, Offset(a.x * w, a.y * w), Offset(b.x * w, b.y * w), s, StrokeCap.Round)
            }
        }
        Glyph.MINUS -> drawLine(color, Offset(w * 0.2f, w * 0.5f), Offset(w * 0.8f, w * 0.5f), w * 0.16f, StrokeCap.Round)
        Glyph.PLUS -> {
            drawLine(color, Offset(w * 0.2f, w * 0.5f), Offset(w * 0.8f, w * 0.5f), w * 0.16f, StrokeCap.Round)
            drawLine(color, Offset(w * 0.5f, w * 0.2f), Offset(w * 0.5f, w * 0.8f), w * 0.16f, StrokeCap.Round)
        }
        Glyph.SHUFFLE -> {
            // SF "arrow.triangle.2.circlepath": two arcs chasing each other.
            val r = w * 0.36f
            val s = Stroke(w * 0.1f, cap = StrokeCap.Round)
            for (start in listOf(200f, 20f)) {
                drawArc(color, startAngle = start, sweepAngle = 130f, useCenter = false,
                    topLeft = Offset(center.x - r, center.y - r), size = Size(2 * r, 2 * r), style = s)
                val a = Math.toRadians((start + 130f).toDouble())
                val tip = Offset(center.x + r * cos(a).toFloat(), center.y + r * sin(a).toFloat())
                val back = Math.toRadians((start + 130f - 90f).toDouble())
                val head = Path().apply {
                    moveTo(tip.x + w * 0.18f * cos(back + 0.6).toFloat(), tip.y + w * 0.18f * sin(back + 0.6).toFloat())
                    lineTo(tip.x, tip.y)
                    lineTo(tip.x + w * 0.18f * cos(back - 0.9).toFloat(), tip.y + w * 0.18f * sin(back - 0.9).toFloat())
                }
                drawPath(head, color, style = Stroke(w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Glyph.CLOCK -> {
            // SF "clock.arrow.circlepath": a clock face inside a looping arrow.
            val r = w * 0.40f
            drawArc(color, startAngle = 200f, sweepAngle = 300f, useCenter = false,
                topLeft = Offset(center.x - r, center.y - r), size = Size(2 * r, 2 * r), style = Stroke(w * 0.08f, cap = StrokeCap.Round))
            val a = Math.toRadians(200.0)
            val tip = Offset(center.x + r * cos(a).toFloat(), center.y + r * sin(a).toFloat())
            val head = Path().apply {
                moveTo(tip.x - w * 0.12f, tip.y - w * 0.10f); lineTo(tip.x, tip.y + w * 0.04f); lineTo(tip.x + w * 0.14f, tip.y - w * 0.06f)
            }
            drawPath(head, color, style = Stroke(w * 0.08f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            val hands = Path().apply {
                moveTo(center.x, center.y - w * 0.22f); lineTo(center.x, center.y); lineTo(center.x + w * 0.15f, center.y + w * 0.1f)
            }
            drawPath(hands, color, style = Stroke(w * 0.08f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** iOS `CircleIconButton.Kind`: the button's gradient, border and glyph colours. */
enum class IconKind(val top: Color, val bottom: Color, val border: Color, val glyph: Color) {
    WOOD(Color(0xFF6E4326), Color(0xFF4A2B16), Palette.strokeWarm.copy(alpha = 0.25f), Palette.iconGlyph),
    WOOD_LIGHT(Color(0xFF8A5330), Color(0xFF5A3319), Palette.strokeWarm.copy(alpha = 0.25f), Palette.iconGlyph),
    RESIGN(Palette.resignTop, Palette.resignBottom, Color(0x4DFFBEAA), Palette.resignGlyph),
}

/** The board theme's Settings button kind (iOS: cognac -> woodLight, else wood). */
val BoardTheme.settingsKind: IconKind get() = if (this == BoardTheme.cognac) IconKind.WOOD_LIGHT else IconKind.WOOD

/** Round icon button (iOS `CircleIconButton`). */
@Composable
fun CircleIconButton(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 40.dp, disabled: Boolean = false,
                     kind: IconKind = IconKind.WOOD, onClick: () -> Unit) {
    Box(
        modifier
            .size(size)
            .graphicsLayer { alpha = if (disabled) 0.4f else 1f }
            .shadow(3.dp, CircleShape)
            .background(Brush.verticalGradient(listOf(kind.top, kind.bottom)), CircleShape)
            .border(1.dp, kind.border, CircleShape)
            .pressable(0.88f, enabled = !disabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(glyph, kind.glyph, size * 0.42f, hole = kind.bottom)
    }
}

/** Green confirm pill with a check (iOS `ConfirmPillButtonStyle`); greyed when [disabled]. */
@Composable
fun ConfirmPill(modifier: Modifier = Modifier, disabled: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .height(40.dp)
            .graphicsLayer { alpha = if (disabled) 0.4f else 1f }
            .shadow(8.dp, CircleShape, ambientColor = Palette.confirmTop, spotColor = Palette.confirmTop)
            .background(Brush.verticalGradient(listOf(Palette.confirmTop, Palette.confirmBottom)), CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
            .pressable(0.95f, enabled = !disabled, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(Glyph.CHECK, Color.White, 18.dp)
    }
}

/** Dark ghost pill (iOS `GhostPillButtonStyle`); [compact] = the tutorial's small variant. */
@Composable
fun GhostPill(text: String, modifier: Modifier = Modifier, glyph: Glyph? = null, disabled: Boolean = false,
              compact: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier
            .graphicsLayer { alpha = if (disabled) 0.4f else 1f }
            .background(Palette.fillWarm.copy(alpha = 0.07f), CircleShape)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), CircleShape)
            .pressable(0.965f, enabled = !disabled, onClick = onClick)
            .padding(horizontal = if (compact) 6.dp else 16.dp, vertical = if (compact) 4.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp),
    ) {
        glyph?.let { GlyphIcon(it, Palette.buttonInk, if (compact) 9.dp else 13.dp) }
        if (text.isNotEmpty()) {
            Text(text, style = if (compact) ThemeFont.sans(11.sp, FontWeight.Bold) else ThemeFont.bodyStrong,
                color = Palette.buttonInk, maxLines = 1)
        }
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

/** Segmented chips (iOS `SegmentedChips`): on-dark by default, or the [parchment] popover context. */
@Composable
fun <T> SegmentedChips(options: List<T>, selected: T, label: (T) -> String, parchment: Boolean = false,
                       onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (parchment) 6.dp else 9.dp)) {
        for (opt in options) {
            val on = opt == selected
            val shape = RoundedCornerShape(if (parchment) 7.dp else 10.dp)
            val fill = when {
                parchment && on -> Brush.linearGradient(listOf(Color(0xFF6E4326), Color(0xFF6E4326)))
                parchment -> Brush.linearGradient(List(2) { Palette.parchmentEdge.copy(alpha = 0.12f) })
                on -> Brush.linearGradient(listOf(Palette.woodFrameTop, Palette.woodFrameBottom))
                else -> Brush.linearGradient(List(2) { Palette.fillWarm.copy(alpha = 0.08f) })
            }
            Box(
                Modifier
                    .weight(1f)
                    .then(if (on && !parchment) Modifier.shadow(5.dp, shape) else Modifier)
                    .background(fill, shape)
                    .then(if (!on && !parchment) Modifier.border(1.dp, Palette.strokeWarm.copy(alpha = 0.2f), shape) else Modifier)
                    .pressable(0.93f) { onSelect(opt) }
                    .padding(vertical = if (parchment) 5.dp else 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(opt), style = TextStyle(fontSize = if (parchment) 12.sp else 12.5.sp, fontWeight = FontWeight.Bold),
                    color = when {
                        on -> Color(0xFFF5ECD6)
                        parchment -> Color(0xFF6E4326)
                        else -> Palette.toastInk
                    }, maxLines = 1)
            }
        }
    }
}

/** Parchment popover container (iOS `ParchmentCard` / the play popovers). */
@Composable
fun ParchmentCard(width: Dp, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .width(width)
            .shadow(17.dp, shape)
            .background(Brush.linearGradient(listOf(Palette.parchmentTop, Palette.parchmentBottom)), shape)
            .border(1.dp, Palette.parchmentEdge.copy(alpha = 0.3f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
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
