package com.haykg.nardi.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Test

/** The board theme is a stored setting: picked once, it comes back on the next launch. */
class ThemeSettingsTest {
    private class MapStore : KeyValueStore {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    @Test
    fun aFreshInstallUsesTheGreenTheme() {
        assertEquals(BoardTheme.green, ThemeSettings(MapStore()).theme.value)
    }

    @Test
    fun aPickedThemeAppliesAtOnceAndSurvivesARestart() {
        val store = MapStore()
        val settings = ThemeSettings(store)
        settings.select(BoardTheme.cognac)
        assertEquals(BoardTheme.cognac, settings.theme.value)
        // A new process reads the same store.
        assertEquals(BoardTheme.cognac, ThemeSettings(store).theme.value)
    }

    @Test
    fun theStoredValueIsTheIosKeyAndId() {
        val store = MapStore()
        ThemeSettings(store).select(BoardTheme.cognac)
        assertEquals(mapOf("nardi.boardTheme" to "cognac"), store.map)
    }

    @Test
    fun anUnknownStoredThemeFallsBackToGreen() {
        val store = MapStore().apply { map["nardi.boardTheme"] = "purple" }
        assertEquals(BoardTheme.green, ThemeSettings(store).theme.value)
    }

    @Test
    fun theThemesAreTheIosThemes() {
        assertEquals(listOf("green", "cognac"), BoardTheme.all.map { it.id })
        // Felt and dice colours copied from iOS Theme.swift (RadialSurface / DiceStyle).
        assertEquals(0xFF356451.toInt(), BoardTheme.green.surface.inner.toArgbInt())
        assertEquals(0xFF6E3F24.toInt(), BoardTheme.cognac.surface.inner.toArgbInt())
        assertEquals(0xFFF1E6C9.toInt(), BoardTheme.cognac.dice.faceTop.toArgbInt())
        assertEquals(0xFF8A5330.toInt(), BoardTheme.cognac.iconButtonTop.toArgbInt())
    }

    @Test
    fun anOnOffSettingDefaultsOnAndSurvivesARestart() {
        val store = MapStore()
        val pips = BoolSetting(store, "nardi.showPipCounts")
        assertEquals(true, pips.value.value)
        pips.set(false)
        assertEquals(false, pips.value.value)
        assertEquals(false, BoolSetting(store, "nardi.showPipCounts").value.value)
        assertEquals(mapOf("nardi.showPipCounts" to "false"), store.map)
        store.map["nardi.autoFlip"] = "garbage"
        assertEquals("unreadable: the default", true, BoolSetting(store, "nardi.autoFlip").value.value)
    }

    private fun Color.toArgbInt(): Int = toArgb()
}
