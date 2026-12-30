package me.rerere.rikkahub.ui.components.ai

/** Action-toolbar state and outer padding. The editor always occupies its own full-width row. */
internal data class GlassComposerLayout(
    val densePadding: Boolean,
    val showMicrophone: Boolean,
    val showSend: Boolean,
)

internal fun glassComposerLayout(
    widthDp: Float,
    editing: Boolean,
    hasDraft: Boolean,
    generating: Boolean,
    asrAvailable: Boolean,
    asrRecording: Boolean,
    voiceActive: Boolean,
    hasQuickMessages: Boolean = false,
    fontScale: Float = 1f,
): GlassComposerLayout {
    val mic = !voiceActive && (asrRecording || (asrAvailable && !hasDraft))
    val send = !asrRecording && (hasDraft || generating || !mic)
    // Dense outer padding is allowed only at sufficient width; the editor never
    // shares a horizontal row with action buttons and never changes its orientation.
    val scale = fontScale.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(1f) ?: 1f
    val minWidth = 300f + (if (hasQuickMessages) 48f else 0f) + (scale - 1f) * 64f
    val densePadding = !editing && widthDp.isFinite() && widthDp >= minWidth
    return GlassComposerLayout(densePadding, mic, send)
}

/** Grow with wrapped text, but leave most of the keyboard-visible window for conversation. */
internal fun composerMaxLines(availableHeightDp: Float, fontScale: Float): Int {
    val height = availableHeightDp.takeIf { it.isFinite() && it > 0f } ?: return 2
    val scale = fontScale.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(0.85f) ?: 1f
    val budget = (height * 0.42f - 32f).coerceAtLeast(0f)
    return (budget / (24f * scale)).toInt().coerceIn(1, 12)
}

/** Choose a one-row strip only when the measured unwrapped text actually fits beside
 * the full-sized controls. The deduction is TextField content padding plus a small
 * measurement margin; measuring at the narrow width avoids width/line-count oscillation.
 */
internal fun composerInlineFits(widthDp: Float, measuredTextDp: Float, controlCount: Int, mustExpand: Boolean): Boolean {
    if (mustExpand || !widthDp.isFinite() || !measuredTextDp.isFinite() || measuredTextDp < 0f || controlCount !in 1..3) return false
    val editorWidth = widthDp - controlCount * 48f
    return editorWidth >= 104f && measuredTextDp + 40f <= editorWidth
}
