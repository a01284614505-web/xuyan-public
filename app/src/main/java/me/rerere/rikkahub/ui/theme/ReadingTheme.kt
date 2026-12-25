package me.rerere.rikkahub.ui.theme

import android.os.Build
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.ui.theme.presets.ClaudeThemePreset

const val BOOK_THEME_ID = "claude"
const val GLASS_THEME_ID = "xuyan-glass"

// Haze 2.1 uses Android's hardware RenderEffect from API 31. Require API 33
// for actual refraction rather than relying on older Glass fallback renderers.
internal const val MIN_BLUR_SDK = 31
internal const val MIN_GLASS_SDK = 33

internal fun availableBackgroundEffects(sdkInt: Int = Build.VERSION.SDK_INT): List<BackgroundEffectType> =
    when {
        sdkInt < MIN_BLUR_SDK -> emptyList()
        sdkInt < MIN_GLASS_SDK -> listOf(BackgroundEffectType.BLUR)
        else -> BackgroundEffectType.entries
    }

val LocalReadingTheme = staticCompositionLocalOf { ReadingTheme.STANDARD }

enum class ReadingTheme {
    STANDARD, BOOK, GLASS;

    val active get() = this != STANDARD
    val glass get() = this == GLASS

    fun assistantBubble(setting: DisplaySetting): Boolean = setting.showAssistantBubble ?: glass

    /** Resolve the actual rendering configuration without altering the saved preference. */
    fun inputEffect(setting: DisplaySetting, sdkInt: Int = Build.VERSION.SDK_INT): DisplaySetting {
        val enabled = sdkInt >= MIN_BLUR_SDK && (if (glass) !setting.reduceGlassEffects else setting.enableBlurEffect)
        if (!enabled) return if (setting.enableBlurEffect) setting.copy(enableBlurEffect = false) else setting

        // Preserve the historical automatic Glass theme when no explicit effect was enabled.
        // Once the user chooses BLUR/GLASS explicitly, respect that choice.
        val desired = if (glass && !setting.enableBlurEffect) BackgroundEffectType.GLASS else setting.backgroundEffectType
        val actual = if (desired == BackgroundEffectType.GLASS && sdkInt < MIN_GLASS_SDK) BackgroundEffectType.BLUR else desired
        return if (setting.enableBlurEffect && setting.backgroundEffectType == actual) setting
        else setting.copy(enableBlurEffect = true, backgroundEffectType = actual)
    }

    fun withInputEffectEnabled(setting: DisplaySetting, enabled: Boolean): DisplaySetting =
        if (glass) setting.copy(reduceGlassEffects = !enabled)
        else setting.copy(enableBlurEffect = enabled)

    fun withInputEffectType(setting: DisplaySetting, type: BackgroundEffectType): DisplaySetting =
        setting.copy(enableBlurEffect = true, backgroundEffectType = type,
            reduceGlassEffects = if (glass) false else setting.reduceGlassEffects)

}

internal val GlassThemePreset by lazy {
    val book = ClaudeThemePreset
    PresetTheme(
        id = GLASS_THEME_ID,
        name = { Text("玻璃") },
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
            primary = Color(0xFFB2CBE8),
            onPrimary = Color(0xFF23394F),
            primaryContainer = Color(0xFF354C66),
            onPrimaryContainer = Color(0xFFDEEBFA),
            secondary = Color(0xFFB9C5D4),
            onSecondary = Color(0xFF293441),
            secondaryContainer = Color(0xFF3C4858),
            onSecondaryContainer = Color(0xFFE0E8F4),
            tertiary = Color(0xFFCBBFDF),
            onTertiary = Color(0xFF3B304D),
            tertiaryContainer = Color(0xFF514560),
            onTertiaryContainer = Color(0xFFEFE6FC),
            background = Color(0xFF191F29),
            surface = Color(0xFF1D2531),
            onBackground = Color(0xFFE6EBF2),
            onSurface = Color(0xFFE5EAF2),
            surfaceVariant = Color(0xFF364252),
            onSurfaceVariant = Color(0xFFBBC6D5),
            outline = Color(0xFF8795A8),
            outlineVariant = Color(0xFF414D60),
            inverseSurface = Color(0xFFE5EAF2),
            inverseOnSurface = Color(0xFF27313F),
            inversePrimary = Color(0xFF526A87),
            surfaceDim = Color(0xFF171D27),
            surfaceBright = Color(0xFF3B4758),
            surfaceContainerLowest = Color(0xFF151B24),
            surfaceContainerLow = Color(0xFF212A36),
            surfaceContainer = Color(0xFF293341),
            surfaceContainerHigh = Color(0xFF2F3B4B),
            surfaceContainerHighest = Color(0xFF384657),
        ),
    )
}

@Composable
internal fun readingTitleStyle(base: TextStyle): TextStyle =
    if (LocalReadingTheme.current.active) base.copy(fontFamily = FontFamily.Serif) else base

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
    val moon = if (dark) Color(0xFF2A3445) else Color(0xFFFFFDFE)
    val mist = if (dark) Color(0xFF293F55) else Color(0xFFDCE9F4)
    val lavender = if (dark) Color(0xFF3C354D) else Color(0xFFE8E2F1)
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
