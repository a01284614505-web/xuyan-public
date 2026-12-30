package me.rerere.rikkahub.ui.theme

import android.os.Build
import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import me.rerere.rikkahub.data.datastore.DisplaySetting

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

enum class ReadingTheme {
    STANDARD, BOOK, GLASS;

    val active get() = this != STANDARD
    val glass get() = this == GLASS

    fun assistantBubble(setting: DisplaySetting): Boolean = setting.showAssistantBubble ?: false

    /** Resolve the actual rendering configuration without altering the saved preference. */
    fun inputEffect(setting: DisplaySetting, sdkInt: Int = Build.VERSION.SDK_INT): DisplaySetting {
        val enabled = sdkInt >= MIN_BLUR_SDK && (if (glass) !setting.reduceGlassEffects else setting.enableBlurEffect)
        if (!enabled) return if (setting.enableBlurEffect) setting.copy(enableBlurEffect = false) else setting

        // A non-glass style's general blur preference must not mask glass refraction.
        val desired = if (glass) setting.glassEffectType ?: BackgroundEffectType.GLASS else setting.backgroundEffectType
        val actual = if (desired == BackgroundEffectType.GLASS && sdkInt < MIN_GLASS_SDK) BackgroundEffectType.BLUR else desired
        return if (setting.enableBlurEffect && setting.backgroundEffectType == actual) setting
        else setting.copy(enableBlurEffect = true, backgroundEffectType = actual)
    }

    fun withInputEffectEnabled(setting: DisplaySetting, enabled: Boolean): DisplaySetting =
        if (glass) setting.copy(reduceGlassEffects = !enabled)
        else setting.copy(enableBlurEffect = enabled)

    fun withInputEffectType(setting: DisplaySetting, type: BackgroundEffectType): DisplaySetting =
        if (glass) setting.copy(glassEffectType = type, reduceGlassEffects = false)
        else setting.copy(enableBlurEffect = true, backgroundEffectType = type)

}
