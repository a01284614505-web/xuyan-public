package me.rerere.rikkahub.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.ui.theme.presets.ClaudeThemePreset

val LocalReadingTheme = staticCompositionLocalOf { ReadingTheme.STANDARD }

internal val GlassThemePreset by lazy {
    val book = ClaudeThemePreset
    PresetTheme(
        id = GLASS_THEME_ID,
        name = { Text("冷雾色") },
        standardLight = book.standardLight.copy(
            primary = Color(0xFF526A87),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFDCE7F5),
            onPrimaryContainer = Color(0xFF273F5D),
            secondary = Color(0xFF5D6878),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFFE2E7EF),
            onSecondaryContainer = Color(0xFF323E50),
            tertiary = Color(0xFF756889),
            onTertiary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFEBE4F3),
            onTertiaryContainer = Color(0xFF413652),
            background = Color(0xFFF7F8FA),
            surface = Color(0xFFF7F8FA),
            onSurface = Color(0xFF242C38),
            onBackground = Color(0xFF242C38),
            surfaceVariant = Color(0xFFE2E7EF),
            onSurfaceVariant = Color(0xFF4B586A),
            outline = Color(0xFF768293),
            outlineVariant = Color(0xFFCED6E1),
            inverseSurface = Color(0xFF2A3342),
            inverseOnSurface = Color(0xFFEFF3F9),
            inversePrimary = Color(0xFFACC8EA),
            surfaceDim = Color(0xFFDCE3ED),
            surfaceBright = Color(0xFFFFFFFF),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF2F5F9),
            surfaceContainer = Color(0xFFE9EEF5),
            surfaceContainerHigh = Color(0xFFE3E9F2),
            surfaceContainerHighest = Color(0xFFDBE2EC),
        ),
        standardDark = book.standardDark.copy(
            background = Color(0xFF0C0C0E),
            surface = Color(0xFF1C1C1E),
            surfaceDim = Color(0xFF0C0C0E),
            surfaceContainerLowest = Color(0xFF101012),
        ),
    )
}

@Composable
internal fun readingTitleStyle(base: TextStyle): TextStyle =
    if (LocalReadingTheme.current == ReadingTheme.BOOK) base.copy(fontFamily = FontFamily.Serif) else base

internal val ReadingComposerShape = RoundedCornerShape(23.dp)
@Composable
internal fun readingBodyStyle(fontFamily: FontFamily, scale: Float = 1f): TextStyle =
    MaterialTheme.typography.bodyLarge.copy(
        fontFamily = fontFamily,
        fontSize = 16.5.sp * scale,
        lineHeight = 29.sp * scale,
        letterSpacing = 0.sp,
    )

@Composable
internal fun Modifier.readingBackdrop(): Modifier {
    if (!LocalReadingTheme.current.glass) return this
    val dark = LocalDarkMode.current
    val base = MaterialTheme.colorScheme.background
    if (dark && base == Color.Black) return this
    // The reading field stays nearly neutral; diffuse light is concentrated at the edges.
    // Optical highlights follow this palette's surfaces, even for a pure-white
    // palette. Do not inject preset-specific blue/purple hues into glass style.
    val colors = MaterialTheme.colorScheme
    val moon = lerp(base, colors.surfaceBright, 0.60f)
    val mist = lerp(base, colors.surfaceContainerHigh, 0.65f)
    val lavender = lerp(base, colors.surfaceContainerLow, 0.65f)
    return drawWithCache {
        val radius = maxOf(size.width, size.height, 1f)
        val highlights = listOf(
            Brush.radialGradient(listOf(moon, moon.copy(alpha = 0f)), Offset(size.width * 0.08f, -size.height * 0.04f), radius * 0.54f),
            Brush.radialGradient(listOf(mist.copy(alpha = 0.82f), mist.copy(alpha = 0f)), Offset(size.width * 1.08f, size.height * 0.17f), radius * 0.49f),
            Brush.radialGradient(listOf(lavender.copy(alpha = 0.66f), lavender.copy(alpha = 0f)), Offset(-size.width * 0.06f, size.height * 1.02f), radius * 0.50f),
        )
        onDrawBehind {
            drawRect(base)
            highlights.forEach { drawRect(it) }
        }
    }
}

@Composable
internal fun readingPageContainer(): Color = when (LocalReadingTheme.current) {
    ReadingTheme.GLASS -> Color.Transparent
    ReadingTheme.BOOK -> MaterialTheme.colorScheme.background
    ReadingTheme.STANDARD -> CustomColors.topBarColors.containerColor
}

@Composable
internal fun readingPageTopBarColors(): TopAppBarColors =
    if (LocalReadingTheme.current.active) {
        TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        )
    } else {
        CustomColors.topBarColors
    }
