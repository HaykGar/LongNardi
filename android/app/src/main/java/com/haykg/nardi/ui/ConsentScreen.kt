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
