package me.rerere.rikkahub.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperContrastTest {
    @Test fun darkAndLightWallpapersChooseOppositeTextEvenWhenAppThemeDiffers() {
        assertTrue(resolveWallpaperContrast(WallpaperTextMode.AUTO, intArrayOf(0xff101018.toInt()), 1f, false).dark)
        assertFalse(resolveWallpaperContrast(WallpaperTextMode.AUTO, intArrayOf(0xffeeeeee.toInt()), 1f, true).dark)
    }

    @Test fun manualChoiceOverridesWallpaper() {
        assertTrue(resolveWallpaperContrast(WallpaperTextMode.WHITE, intArrayOf(-1), 1f, false).dark)
        assertFalse(resolveWallpaperContrast(WallpaperTextMode.BLACK, intArrayOf(0xff000000.toInt()), 1f, true).dark)
    }

    @Test fun mixedWallpaperNeedsMoreContrastProtectionThanSolidMatchingWallpaper() {
        val dark = 0xff000000.toInt()
        val white = -1
        val mixed = intArrayOf(dark, white)
        val whiteText = resolveWallpaperContrast(WallpaperTextMode.WHITE, mixed, 1f, false)
        val blackText = resolveWallpaperContrast(WallpaperTextMode.BLACK, mixed, 1f, true)
        assertTrue(whiteText.scrimOpacity in 0.50f..0.56f)
        assertTrue(blackText.scrimOpacity in 0.45f..0.56f)
        assertEquals(0.08f, resolveWallpaperContrast(WallpaperTextMode.WHITE, intArrayOf(dark), 1f, false).scrimOpacity, 0.001f)
    }

    @Test fun absentTransparentAndZeroOpacityImagesRespectFallback() {
        assertTrue(resolveWallpaperContrast(WallpaperTextMode.AUTO, null, 1f, true).dark)
        assertFalse(resolveWallpaperContrast(WallpaperTextMode.AUTO, intArrayOf(0), 1f, false).dark)
        assertTrue(resolveWallpaperContrast(WallpaperTextMode.AUTO, intArrayOf(-1), 0f, true).dark)
    }
}
