package me.rerere.rikkahub.ui.components.ai

/** Keep all 48 dp touch targets and a usable text area on compact devices. */
internal data class GlassComposerLayout(
    val compact: Boolean,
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
    // Plus/mic/send are independent touch targets; reserve text width even when two
    // actions are visible. Existing two-row layout remains the accessible fallback.
    // Reserve the widest action combination so incoming text/voice never switches layout mid-draft.
    // The TextField can additionally contain a 48 dp quick-message icon and a fullscreen editor
    // icon. At 300 dp, quick messages with a long draft would leave the actual text almost no space.
    // Large text also needs proportionally more room (do not disable accessibility font scaling).
    val scale = fontScale.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(1f) ?: 1f
    val minWidth = 300f + (if (hasQuickMessages) 48f else 0f) + (scale - 1f) * 64f
    val compact = !editing && widthDp.isFinite() && widthDp >= minWidth
    return GlassComposerLayout(compact, mic, send)
}

/** Grow with wrapped text, but leave most of the keyboard-visible window for conversation. */
internal fun composerMaxLines(availableHeightDp: Float, fontScale: Float): Int {
    val height = availableHeightDp.takeIf { it.isFinite() && it > 0f } ?: return 2
    val scale = fontScale.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(0.85f) ?: 1f
    val budget = (height * 0.42f - 32f).coerceAtLeast(0f)
    return (budget / (24f * scale)).toInt().coerceIn(1, 12)
}
