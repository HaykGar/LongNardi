package com.haykg.nardi.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Theme tokens copied verbatim from iOS `Theme.swift` (`Palette`, `RadialSurface`,
 * `DiceStyle`). iOS is the source of truth; change a colour there first, then here.
 */
object Palette {
    // Text tones
    val cream = Color(0xFFF3E6CD)
    val creamDim = Color(0xFFC9B898)
    val muted = Color(0xFF9C8768)
    val sectionLabel = Color(0xFFB0623A)
    val buttonInk = Color(0xFFE7D6B4)
    val toastInk = Color(0xFFDCC9A6)
    val iconGlyph = Color(0xFFF0D9B0)
    val resignGlyph = Color(0xFFFFDCCB)
    val overlayBadge = Color(0xFFEFE4CD)

    // Accents
    val accentTop = Color(0xFFC9762F)
    val accentBottom = Color(0xFFA3541F)
    val accentSoft = Color(0xFFE9A25F)
    val dieRing = Color(0xFFE0B64A)

    // Semantic status
    val confirmTop = Color(0xFF3EA45A)
    val confirmBottom = Color(0xFF2C7D42)
    val resignTop = Color(0xFF8A2F22)
    val resignBottom = Color(0xFF5E1D15)
    val destructiveInk = Color(0xFF9A2A1A)
    val winText = Color(0xFF7FD39A)
    val lossText = Color(0xFFE59B8C)
    val marsStar = Color(0xFFFFD76A)
    val evalPos = Color(0xFF7FD39A)
    val evalNeg = Color(0xFFE59B8C)
    val winFill = listOf(confirmTop, confirmBottom)
    val lossFill = listOf(Color(0xFFC2452F), Color(0xFF9A2F1E))

    // History rows
    val rowFill = Color(0x0DFFF5E1)
    val rowStroke = Color(0x1AFFDCAA)

    // Parchment (popovers)
    val parchmentTop = Color(0xFFF3E8D2)
    val parchmentBottom = Color(0xFFE4D3AF)
    val parchmentInk = Color(0xFF3A2410)
    val parchmentEdge = Color(0xFF5A3719)

    // Board (wood)
    val woodFrameTop = Color(0xFF7D4527)
    val woodFrameBottom = Color(0xFF582D16)
    val leafTop = Color(0xFF8A5330)
    val leafBottom = Color(0xFF6B3D20)
    val centerBarTop = Color(0xFF4A2814)
    val centerBarBottom = Color(0xFF341D0D)
    val trayTop = Color(0xFF5C1616)
    val trayBottom = Color(0xFF380C0C)
    val pipBadgeTop = Color(0xFFDCC69D)
    val pipBadgeBottom = Color(0xFFB89A63)
    val pipBadgeInk = Color(0xFF3A2410)
    val gutterPinTop = Color(0xFFE6C46A)
    val gutterPinBottom = Color(0xFFA97F28)

    // Triangle points (alternate cream/dark per column parity)
    val pointCream = Color(0xFFE8D1A2)
    val pointDark = Color(0xFF66391D)

    // Bear-off tray chips
    val trayChipBlackTop = Color(0xFF3A2A1C)
    val trayChipBlackBottom = Color(0xFF140D07)
    val trayChipBlackEdge = Color(0xFFC99A45)
    val trayChipWhiteTop = Color(0xFFFCF5E2)
    val trayChipWhiteBottom = Color(0xFFDCC38B)
    val trayChipWhiteEdge = Color(0xFF7C5A2E)

    // Checkers: radial stops (0, 0.66, 1)
    val whiteCheckerStops = listOf(Color(0xFFFDF6E4), Color(0xFFEAD7AB), Color(0xFFD6BD88))
    val blackCheckerStops = listOf(Color(0xFF4C3726), Color(0xFF241812), Color(0xFF120B06))
    val whiteCheckerRing = Color(0xFF5B3D1C)
    val whiteCheckerInner = Color(0x6678562A)
    val whiteCheckerCountInk = Color(0xFF5B3F1E)
    val blackCheckerRing = Color(0xFFC99A45)
    val blackCheckerInner = Color(0x80C99A45)
    val blackCheckerCountInk = Color(0xFFF2E6C8)

    // Board affordances
    val startDotStops = listOf(Color(0xFF9CF5A6), Color(0xFF3AA84E))
    val selectionStroke = Color(0xFFE0B64A)

    // Reusable translucent bases (compose with .copy(alpha = ...))
    val fillWarm = Color(0xFFFFF0D7)
    val strokeWarm = Color(0xFFFFDCAA)

    // Wood: the walnut of the round buttons, the "on" chip and switch on parchment
    // (iOS CircleIconButton.Kind.wood / woodLight = the green / cognac board themes' icon buttons)
    val wood = Color(0xFF6E4326)
    val woodDeep = Color(0xFF4A2B16)
    val woodLight = Color(0xFF8A5330)
    val woodLightDeep = Color(0xFF5A3319)
    val iconButtonTop = wood
    val iconButtonBottom = woodDeep
    val resignStroke = Color(0x4DFFBEAA)
    /** Ink on a selected chip; the knob of a pill switch. */
    val chipOnInk = Color(0xFFF5ECD6)
    /** The centre of the Home ribbon's gear. */
    val ribbonGearHole = Color(0xFF2E1D11)
    /** Decline in the pass & play resign response. */
    val answerNo = Color(0xFFE5483B)
    /** The tour coach card's body text. */
    val coachInk = Color(0xFF5A4426)
    // Home nav card (iOS Grad.homeNavCard: wood -> transparent)
    val homeNavCardTop = wood
    val homeNavCardBottom = Color(0x00482915)
}

/** Dice art (iOS `DiceStyle`): classic for the green board theme, bone for cognac. */
data class DiceStyle(val faceTop: Color, val faceBottom: Color, val pip: Color, val border: Color) {
    companion object {
        val classic = DiceStyle(Color(0xFFFFFFFF), Color(0xFFE9E6DD), Color(0xFF2A2118), Color(0x14000000))
        val bone = DiceStyle(Color(0xFFF1E6C9), Color(0xFFD9C49B), Color(0xFF4A3320), Color(0x594A3320))
    }
}

/** Full-bleed radial screen surface (iOS `RadialSurface`). */
data class RadialSurface(
    val inner: Color,
    val outer: Color,
    val centerX: Float,
    val centerY: Float,
    val radiusFactor: Float,
) {
    companion object {
        val home = RadialSurface(Color(0xFF3C2617), Color(0xFF1A0F08), 0.22f, 0.24f, 0.90f)
        val analysis = RadialSurface(Color(0xFF2C1B0E), Color(0xFF150B04), 0.50f, -0.10f, 0.95f)
        val history = RadialSurface(Color(0xFF33200F), Color(0xFF160C05), 0.50f, -0.10f, 0.95f)
        val feltGreen = RadialSurface(Color(0xFF356451), Color(0xFF173026), 0.50f, 0.40f, 0.90f)
        val feltCognac = RadialSurface(Color(0xFF6E3F24), Color(0xFF37200F), 0.50f, 0.38f, 0.92f)
    }
}

/**
 * The board look (iOS `BoardTheme`): the felt behind the board, the dice and the
 * round icon buttons. [id] is the stored value, shared with iOS.
 */
data class BoardTheme(
    val id: String,
    val label: String,
    val surface: RadialSurface,
    val dice: DiceStyle,
    val iconButtonTop: Color,
    val iconButtonBottom: Color,
) {
    companion object {
        val green = BoardTheme("green", "Green felt", RadialSurface.feltGreen, DiceStyle.classic,
            Palette.wood, Palette.woodDeep)
        val cognac = BoardTheme("cognac", "Cognac", RadialSurface.feltCognac, DiceStyle.bone,
            Palette.woodLight, Palette.woodLightDeep)
        val all = listOf(green, cognac)

        /** iOS `BoardTheme(rawValue:)`: anything but "cognac" is green. */
        fun fromId(id: String?): BoardTheme = if (id == cognac.id) cognac else green

        /** Same key as iOS `BoardTheme.storageKey`. */
        const val STORAGE_KEY = "nardi.boardTheme"
    }
}

/** The few string settings the app stores (SharedPreferences in the app, a map in tests). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

/** The selected [BoardTheme]: read once from [store], written back on every pick. */
class ThemeSettings(private val store: KeyValueStore) {
    private val _theme = MutableStateFlow(BoardTheme.fromId(store.getString(BoardTheme.STORAGE_KEY)))
    val theme: StateFlow<BoardTheme> = _theme.asStateFlow()

    fun select(theme: BoardTheme) {
        _theme.value = theme
        store.putString(BoardTheme.STORAGE_KEY, theme.id)
    }
}

/**
 * Animation speed (iOS `AnimationSpeed`), stored under the iOS key with the iOS raw
 * values. Shown in the tour's Settings menu; it sets how long one checker slide
 * takes ([flightMs], iOS `Motion.Duration.move` / `moveLow`).
 */
enum class AnimationSpeed(val label: String, val flightMs: Long) {
    HIGH("High", 300), LOW("Low", 460);

    companion object {
        const val STORAGE_KEY = "nardi.animationSpeed"
        fun fromLabel(s: String?): AnimationSpeed = entries.firstOrNull { it.label == s } ?: HIGH
    }
}

/** The board theme in effect for everything drawn below it. */
val LocalBoardTheme = staticCompositionLocalOf { BoardTheme.green }

/**
 * An on/off setting kept in [store] under [key] (stored as "true" / "false"), such
 * as "Show pip counts" (iOS `PipDisplay`) or "Flip board each turn" (iOS `BoardFlip`).
 */
class BoolSetting(private val store: KeyValueStore, private val key: String, default: Boolean = true) {
    private val _value = MutableStateFlow(store.getString(key)?.toBooleanStrictOrNull() ?: default)
    val value: StateFlow<Boolean> = _value.asStateFlow()

    fun set(on: Boolean) {
        _value.value = on
        store.putString(key, on.toString())
    }
}
