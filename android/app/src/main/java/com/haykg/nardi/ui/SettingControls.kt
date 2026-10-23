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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

// Settings shared by the Settings screen, the in-game Settings popover and the
// tour's menu (iOS HomeView.swift / GameView.swift). One composable per setting,
// each bound by its caller to the one stored value ("one control, one place").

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
                .background(if (on) Palette.wood else Palette.parchmentEdge.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
        ) {
            Box(
                Modifier.offset(x = knobX, y = 2.dp).size(19.dp).shadow(1.dp, CircleShape)
                    .background(Palette.chipOnInk, CircleShape),
            )
        }
    }
}


/** The settings a game's Settings popover shows (iOS GameView), each with its setter. */
data class PlaySettings(
    val speed: AnimationSpeed = AnimationSpeed.HIGH,
    val onSpeed: (AnimationSpeed) -> Unit = {},
    val showPips: Boolean = true,
    val onShowPips: (Boolean) -> Unit = {},
    val autoFlip: Boolean = true,
    val onAutoFlip: (Boolean) -> Unit = {},
    val sharing: Boolean = true,
    val onSharing: (Boolean) -> Unit = {},
)

/** Animation speed chips (iOS `AnimationSpeedSetting`), bound to [AnimationSpeed.STORAGE_KEY]. */
@Composable
fun AnimationSpeedSetting(speed: AnimationSpeed, onChange: (AnimationSpeed) -> Unit, context: SettingContext,
                          label: String = "Animation speed") {
    val parchment = context == SettingContext.PARCHMENT
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel(label, if (parchment) Palette.parchmentInk.copy(alpha = 0.6f) else Palette.creamDim)
        SegmentedChips(AnimationSpeed.entries, speed, { it.label }, parchment = parchment, onSelect = onChange)
    }
}

/** "Show pip counts" on the board (iOS `PipDisplay`, default on). */
@Composable
fun ShowPipsSetting(on: Boolean, onChange: (Boolean) -> Unit, context: SettingContext) =
    SettingSwitch("Show pip counts", on, onChange, context)

/** Pass & play: "Flip board each turn" to whoever is on move (iOS `BoardFlip`, default on). */
@Composable
fun FlipBoardSetting(on: Boolean, onChange: (Boolean) -> Unit, context: SettingContext) =
    SettingSwitch("Flip board each turn", on, onChange, context)

@Composable
private fun SettingSwitch(title: String, on: Boolean, onChange: (Boolean) -> Unit, context: SettingContext) {
    PillToggle(on, onChange) {
        Text(title, style = ThemeFont.bodyStrong,
            color = if (context == SettingContext.PARCHMENT) Palette.parchmentInk else Palette.cream)
    }
}
