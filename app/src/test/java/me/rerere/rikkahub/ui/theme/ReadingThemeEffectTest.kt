package me.rerere.rikkahub.ui.theme

import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import me.rerere.rikkahub.data.datastore.DisplaySetting
import org.junit.Assert.*
import org.junit.Test

class ReadingThemeEffectTest {
    @Test fun allThemesAlwaysUseSolidBelowAndroid12() {
        for (sdk in listOf(26, 29, 30)) for (theme in ReadingTheme.entries) for (type in BackgroundEffectType.entries) {
            val saved = DisplaySetting(enableBlurEffect = true, backgroundEffectType = type)
            assertFalse(theme.inputEffect(saved, sdk).enableBlurEffect)
            assertTrue(saved.enableBlurEffect)
            assertEquals(type, saved.backgroundEffectType)
            assertTrue(availableBackgroundEffects(sdk).isEmpty())
        }
    }

    @Test fun android12UsesBlurAndPreservesGlassPreference() {
        val saved = DisplaySetting(enableBlurEffect = true, backgroundEffectType = BackgroundEffectType.GLASS)
        for (sdk in listOf(31, 32)) for (theme in ReadingTheme.entries) {
            val effective = theme.inputEffect(saved, sdk)
            assertTrue(effective.enableBlurEffect)
            assertEquals(BackgroundEffectType.BLUR, effective.backgroundEffectType)
            assertEquals(BackgroundEffectType.GLASS, saved.backgroundEffectType)
            assertEquals(listOf(BackgroundEffectType.BLUR), availableBackgroundEffects(sdk))
        }
    }

    @Test fun glassAutomaticModeCanBeTurnedOffAndExplicitBlurPersists() {
        val theme = ReadingTheme.GLASS
        val legacy = DisplaySetting(enableBlurEffect = false)
        assertEquals(BackgroundEffectType.GLASS, theme.inputEffect(legacy, 33).backgroundEffectType)
        assertTrue(theme.inputEffect(legacy, 33).enableBlurEffect)
        assertEquals(BackgroundEffectType.BLUR, theme.inputEffect(legacy, 31).backgroundEffectType)
        val off = theme.withInputEffectEnabled(legacy, false)
        assertFalse(theme.inputEffect(off, 33).enableBlurEffect)
        val on = theme.withInputEffectEnabled(off, true)
        assertTrue(theme.inputEffect(on, 33).enableBlurEffect)
        val explicit = theme.withInputEffectType(on, BackgroundEffectType.BLUR)
        assertEquals(BackgroundEffectType.BLUR, theme.inputEffect(explicit, 33).backgroundEffectType)
        val disabled = theme.withInputEffectEnabled(explicit, false)
        assertFalse(theme.inputEffect(disabled, 33).enableBlurEffect)
        assertEquals(BackgroundEffectType.BLUR, theme.inputEffect(theme.withInputEffectEnabled(disabled, true), 33).backgroundEffectType)
    }

    @Test fun standardAndBookHonorExplicitSwitchAndType() {
        for (theme in listOf(ReadingTheme.STANDARD, ReadingTheme.BOOK)) {
            val off = DisplaySetting(enableBlurEffect = false, backgroundEffectType = BackgroundEffectType.GLASS)
            assertFalse(theme.inputEffect(off, 33).enableBlurEffect)
            val on = theme.withInputEffectEnabled(off, true)
            assertTrue(theme.inputEffect(on, 33).enableBlurEffect)
            assertEquals(BackgroundEffectType.GLASS, theme.inputEffect(on, 33).backgroundEffectType)
            assertFalse(theme.inputEffect(theme.withInputEffectEnabled(on, false), 33).enableBlurEffect)
        }
        assertEquals(BackgroundEffectType.entries, availableBackgroundEffects(33))
    }
}
