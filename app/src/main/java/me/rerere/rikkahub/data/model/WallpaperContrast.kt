package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import kotlin.math.pow

@Serializable
enum class WallpaperTextMode { AUTO, WHITE, BLACK }

/** Dark means a dark backdrop with white foreground; the reverse uses black text. */
internal data class WallpaperContrast(val dark: Boolean, val scrimOpacity: Float)

private fun linearChannel(value: Double): Double =
    if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)

private fun wallpaperLuminance(pixel: Int, opacity: Float, dark: Boolean, scrim: Float): Double {
    val base = if (dark) 0.0 else 1.0
    val alpha = ((pixel ushr 24) and 255) / 255.0 * opacity * (1.0 - scrim)
    fun channel(shift: Int) = linearChannel(base + (((pixel ushr shift) and 255) / 255.0 - base) * alpha)
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}

internal fun resolveWallpaperContrast(
    mode: WallpaperTextMode,
    pixels: IntArray?,
    opacity: Float,
    fallbackDark: Boolean,
): WallpaperContrast {
    val imageOpacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f
    val samples = pixels?.takeIf { it.isNotEmpty() }
    val dark = when (mode) {
        WallpaperTextMode.WHITE -> true
        WallpaperTextMode.BLACK -> false
        WallpaperTextMode.AUTO -> samples?.let { values ->
            values.map { wallpaperLuminance(it, imageOpacity, fallbackDark, 0f) }.average() < 0.179
        } ?: fallbackDark
    }
    // No readable thumbnail yet (including animated/unsupported images): protect the text.
    if (samples == null) return WallpaperContrast(dark, 0.56f)
    fun readable(alpha: Float): Boolean = samples.all {
        val luminance = wallpaperLuminance(it, imageOpacity, dark, alpha)
        val contrast = if (dark) 1.05 / (luminance + 0.05) else (luminance + 0.05) / 0.05
        contrast >= 4.5
    }
    // Preserve as much of the wallpaper as possible while screening high-contrast areas.
    var low = 0.08f
    var high = 0.56f
    if (readable(low)) return WallpaperContrast(dark, low)
    repeat(12) {
        val mid = (low + high) / 2f
        if (readable(mid)) high = mid else low = mid
    }
    return WallpaperContrast(dark, high)
}
