package me.rerere.rikkahub.ui.theme

import me.rerere.rikkahub.data.datastore.Settings

// Stable storage keys. themeId remains the currently selected palette for existing consumers.
internal const val STANDARD_LAYOUT = "standard"

internal val ReadingTheme.layoutKey: String
    get() = when (this) {
        ReadingTheme.BOOK -> BOOK_THEME_ID
        ReadingTheme.GLASS -> GLASS_THEME_ID
        ReadingTheme.STANDARD -> STANDARD_LAYOUT
    }

internal fun Settings.readingLayout(dynamicAvailable: Boolean): ReadingTheme {
    // Untouched 205 configurations (including dynamic color) keep their original layout.
    val key = displaySetting.layoutOverride
        ?: if (dynamicColor && dynamicAvailable) STANDARD_LAYOUT else themeId
    return when (key) {
        BOOK_THEME_ID -> ReadingTheme.BOOK
        GLASS_THEME_ID -> ReadingTheme.GLASS
        else -> ReadingTheme.STANDARD
    }
}

internal val ReadingTheme.originalPalette: String
    get() = if (this == ReadingTheme.STANDARD) "sakura" else layoutKey

// Palette is global; saved per-layout preferences from 206 are retained for
// backwards compatibility, but must never replace a user's active color.
private const val FALLBACK_PALETTE = "sakura"

private fun Settings.validPalette(id: String): Boolean =
    PresetThemes.any { it.id == id } || customThemes.any { it.id == id }

internal fun Settings.paletteFor(): String =
    themeId.takeIf { validPalette(it) } ?: FALLBACK_PALETTE

internal fun Settings.selectLayout(next: ReadingTheme): Settings =
    copy(displaySetting = displaySetting.copy(layoutOverride = next.layoutKey))

internal fun Settings.selectPalette(id: String, layout: ReadingTheme): Settings {
    if (!validPalette(id)) return this
    // Anchor the legacy implicit layout before changing its old themeId key.
    return copy(themeId = id, dynamicColor = false, displaySetting = displaySetting.copy(
        layoutOverride = displaySetting.layoutOverride ?: layout.layoutKey,
    ))
}

internal fun Settings.removePalette(id: String, layout: ReadingTheme): Settings {
    if (customThemes.none { it.id == id }) return this
    return copy(
        customThemes = customThemes.filterNot { it.id == id },
        themeId = if (themeId == id) FALLBACK_PALETTE else themeId,
        displaySetting = displaySetting.copy(
            layoutOverride = displaySetting.layoutOverride ?: layout.layoutKey,
            layoutPalettes = displaySetting.layoutPalettes.filterValues { it != id },
        ),
    )
}
