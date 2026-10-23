package com.haykg.nardi.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.haykg.nardi.upload.SharingConsent

/**
 * The first-launch page (iOS `ConsentNoticeView`), shown until the player
 * acknowledges it once: finished games are shared anonymously, and Settings turns
 * that off. No game is uploaded before it has been acknowledged.
 */
@Composable
fun ConsentNoticeScreen(onAcknowledge: () -> Unit) {
    Box(Modifier.fillMaxSize().radialSurface(RadialSurface.home)) {
        Column(
            Modifier.align(Alignment.Center).safeDrawingPadding().widthIn(max = 420.dp).padding(24.dp)
                .offset(x = (-20).dp), // optical nudge left, as on iOS
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            GlyphIcon(Glyph.CHART, Palette.accentSoft, 34.dp)
            Text(SharingConsent.NOTICE_COPY, style = ThemeFont.bodyText, color = Palette.cream, textAlign = TextAlign.Center)
            PrimaryCta("Got it", onClick = onAcknowledge)
        }
    }
}

/** Where a setting sits: on the dark Settings card or in a parchment popover (iOS `ChipContext`). */
enum class SettingContext { ON_DARK, PARCHMENT }

/** "Share anonymous game data" (default on), bound to the one stored setting (iOS `ShareGameDataSetting`). */
@Composable
fun ShareGameDataSetting(on: Boolean, onChange: (Boolean) -> Unit, context: SettingContext) {
    val parchment = context == SettingContext.PARCHMENT
    PillToggle(on, onChange) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Share anonymous game data", style = ThemeFont.bodyStrong,
                color = if (parchment) Palette.parchmentInk else Palette.cream)
            Text("Finished games help improve Nardi.", style = ThemeFont.caption,
                color = if (parchment) Palette.parchmentInk.copy(alpha = 0.7f) else Palette.creamDim)
        }
    }
}

/** A label with a pill switch on the right (iOS `PillToggleStyle.flip`); the whole row toggles. */
@Composable
fun PillToggle(on: Boolean, onChange: (Boolean) -> Unit, label: @Composable () -> Unit) {
    val knobX by animateDpAsState(if (on) 19.dp else 2.dp, spring(dampingRatio = 0.7f), label = "knob")
    Row(
        Modifier.fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Switch) { onChange(!on) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { label() }
        Spacer(Modifier.size(8.dp))
        Box(
            Modifier.size(40.dp, 23.dp)
                .background(if (on) Color(0xFF6E4326) else Palette.parchmentEdge.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
        ) {
            Box(
                Modifier.offset(x = knobX, y = 2.dp).size(19.dp).shadow(1.dp, CircleShape)
                    .background(Color(0xFFF5ECD6), CircleShape),
            )
        }
    }
}
