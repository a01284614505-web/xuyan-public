package me.rerere.rikkahub.ui.theme

import androidx.compose.ui.graphics.luminance
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.putSettings
import me.rerere.rikkahub.data.datastore.toSettings
import org.junit.Assert.*
import org.junit.Test

class ReadingPaletteTest {
    @Test fun oldPreferencesPreserveLayoutColorsAndGlassFallback() {
        for ((id, layout) in listOf(
            BOOK_THEME_ID to ReadingTheme.BOOK, GLASS_THEME_ID to ReadingTheme.GLASS,
            "sakura" to ReadingTheme.STANDARD,
        )) {
            val settings = mutablePreferencesOf(
                stringPreferencesKey("theme_id") to id,
                stringPreferencesKey("display_setting") to """{"reduceGlassEffects":true}""",
            ).toSettings()
            assertEquals(layout, settings.readingLayout(true))
            assertEquals(id, settings.paletteFor())
            assertTrue(settings.displaySetting.reduceGlassEffects)
            for (dark in listOf(false, true)) {
                assertSame(findPresetTheme(id).getColorScheme(dark),
                    findThemeById(settings.paletteFor(), settings.customThemes)!!.getColorScheme(dark))
            }
        }
    }

    @Test fun globalPaletteSurvivesEveryStyleAndPreferencesRoundTrip() {
        val custom = CustomTheme(name = "fixture", primaryColorArgb = 0xFFB32976)
        // 206 migration: old per-style palette history must not change today's selection.
        val legacyHistory = mapOf("standard" to "sakura", BOOK_THEME_ID to "minimal", GLASS_THEME_ID to "black")
        val source = Settings(customThemes = listOf(custom))
        val legacy = source.copy(displaySetting = source.displaySetting.copy(layoutPalettes = legacyHistory))
        for (palette in listOf("minimal", "black", BOOK_THEME_ID, GLASS_THEME_ID, custom.id)) {
            var current = legacy.selectPalette(palette, ReadingTheme.BOOK)
            for (layout in ReadingTheme.entries + ReadingTheme.entries.reversed()) {
                current = current.selectLayout(layout)
                assertEquals(layout, current.readingLayout(true))
                assertEquals(palette, current.paletteFor())
                assertEquals(legacyHistory, current.displaySetting.layoutPalettes)
                val prefs = mutablePreferencesOf()
                prefs.putSettings(current)
                current = prefs.toSettings()
                assertEquals(layout, current.readingLayout(true))
                assertEquals(palette, current.themeId)
                assertEquals(custom, current.customThemes.single())
            }
        }
    }

    @Test fun selectingPaletteDoesNotChangeAnExplicitStyle() {
        val glass = Settings().selectLayout(ReadingTheme.GLASS)
        val white = glass.selectPalette("minimal", ReadingTheme.BOOK)
        assertEquals(ReadingTheme.GLASS, white.readingLayout(true))
        assertEquals("minimal", white.themeId)
        assertEquals(white, white.selectPalette("missing", ReadingTheme.STANDARD))
        val book = white.selectLayout(ReadingTheme.BOOK)
        assertEquals("minimal", book.paletteFor())
        assertEquals(BOOK_THEME_ID, book.selectPalette(ReadingTheme.BOOK.originalPalette, ReadingTheme.BOOK).themeId)
    }

    @Test fun dynamicColorPreservesExplicitLayoutAndLegacyBehavior() {
        val old = Settings(themeId = GLASS_THEME_ID, dynamicColor = true)
        assertEquals(ReadingTheme.STANDARD, old.readingLayout(true))
        assertEquals(ReadingTheme.GLASS, old.readingLayout(false))
        val explicit = old.selectLayout(ReadingTheme.BOOK).selectLayout(ReadingTheme.GLASS)
        assertEquals(GLASS_THEME_ID, explicit.themeId)
        assertTrue(explicit.dynamicColor)
        assertEquals(ReadingTheme.GLASS, explicit.readingLayout(true))
        val manual = explicit.selectPalette("sakura", ReadingTheme.GLASS)
        assertFalse(manual.dynamicColor)
        assertEquals(ReadingTheme.GLASS, manual.readingLayout(true))
        assertEquals("sakura", manual.themeId)
    }

    @Test fun deletedAndMissingReferencesFallBackWithoutChangingLayout() {
        val custom = CustomTheme(name = "fixture")
        val set = Settings(customThemes = listOf(custom))
            .selectPalette(custom.id, ReadingTheme.BOOK)
            .selectLayout(ReadingTheme.GLASS)
            .selectPalette(custom.id, ReadingTheme.GLASS)
        val cleared = set.removePalette(custom.id, ReadingTheme.GLASS)
        assertEquals("sakura", cleared.themeId)
        assertEquals("sakura", cleared.selectLayout(ReadingTheme.BOOK).themeId)
        assertEquals("sakura", set.copy(customThemes = emptyList()).paletteFor())
        assertTrue(cleared.displaySetting.layoutPalettes.isEmpty())
    }

    @Test fun extremeSeedsHaveReadableBodyTextInBothModes() {
        for (seed in listOf(0xFF000000L, 0xFFFFFFFFL, 0xFFFFFF00L, 0xFF0000FFL)) {
            val theme = CustomTheme(name = "extreme", primaryColorArgb = seed)
            for (dark in listOf(false, true)) {
                val colors = theme.generateColorScheme(dark)
                val foreground = colors.onSurface.luminance()
                for (surface in listOf(colors.background, colors.surface, colors.surfaceContainerLow)) {
                    val background = surface.luminance()
                    assertTrue((maxOf(foreground, background) + 0.05f) /
                        (minOf(foreground, background) + 0.05f) >= 4.5f)
                }
            }
        }
    }
}
