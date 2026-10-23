package com.haykg.nardi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

/**
 * Global Settings, reached from Home (iOS `SettingsView`): the board theme, applied
 * at once to the felt, dice and buttons everywhere and kept across launches, the
 * animation speed and the "Share anonymous game data" switch.
 */
@Composable
fun SettingsScreen(theme: BoardTheme, onTheme: (BoardTheme) -> Unit, speed: AnimationSpeed,
                   onSpeed: (AnimationSpeed) -> Unit, sharing: Boolean, onSharing: (Boolean) -> Unit,
                   onBack: () -> Unit) {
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
                    FittedText("Settings", ThemeFont.serif(40.sp, FontWeight.Bold), Palette.cream, maxWidth = leftW.dp)
                    Text("These apply everywhere. You can also change them from Settings during a game.",
                        style = ThemeFont.bodyText, color = Palette.creamDim)
                    Row(
                        Modifier.padding(top = 4.dp).pressable(0.96f, onClick = onBack),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GlyphIcon(Glyph.CHEVRON_LEFT, Palette.muted, 11.dp)
                        Text("Back to Home", style = ThemeFont.caption, color = Palette.muted)
                    }
                }
                val shape = RoundedCornerShape(18.dp)
                Column(
                    Modifier.width(rightW.dp)
                        .background(Brush.linearGradient(listOf(Palette.homeNavCardTop, Palette.homeNavCardBottom)), shape)
                        .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape)
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SectionLabel("Board theme", Palette.creamDim)
                    SegmentedChips(BoardTheme.all, theme, { it.label }, onSelect = onTheme)
                    ThemePreview(theme)
                    SettingsDivider()
                    AnimationSpeedSetting(speed, onSpeed, SettingContext.ON_DARK)
                    SettingsDivider()
                    ShareGameDataSetting(sharing, onSharing, SettingContext.ON_DARK)
                }
            }
        }
    }
}

@Composable
private fun SettingsDivider() =
    Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(Palette.strokeWarm.copy(alpha = 0.2f)))

/** A small swatch of the selected theme: its felt with a die and the Settings button on it. */
@Composable
private fun ThemePreview(theme: BoardTheme) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth().height(64.dp)
            .clip(shape)
            .radialSurface(theme.surface)
            .border(1.dp, Palette.strokeWarm.copy(alpha = 0.18f), shape),
    ) {
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            DieFace(5, 32.dp, style = theme.dice, primary = true)
            DieFace(3, 32.dp, style = theme.dice)
            Box(Modifier.width(10.dp))
            CircleIconButton(Glyph.GEAR, Modifier.size(36.dp), size = 36.dp, kind = theme.settingsKind) {}
        }
    }
}
