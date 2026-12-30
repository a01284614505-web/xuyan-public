package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.ReasoningType

enum class ReasoningCardState(val expanded: Boolean) {
    Collapsed(false),
    Preview(true),
    Expanded(true),
}

/** Non-streaming and final-snapshot-only summaries can enter composition already finished. */
internal fun initialReasoningCardState(
    loading: Boolean,
    showThinking: Boolean,
    autoClose: Boolean,
): ReasoningCardState = when {
    !showThinking -> ReasoningCardState.Collapsed
    loading -> ReasoningCardState.Preview
    autoClose -> ReasoningCardState.Collapsed
    else -> ReasoningCardState.Expanded
}

internal fun resolveReasoningCardState(
    current: ReasoningCardState,
    loading: Boolean,
    showThinking: Boolean,
    autoClose: Boolean,
): ReasoningCardState = when {
    !showThinking && current == ReasoningCardState.Preview -> ReasoningCardState.Collapsed
    loading && !current.expanded && showThinking -> ReasoningCardState.Preview
    !loading && current.expanded && autoClose -> ReasoningCardState.Collapsed
    !loading && current.expanded -> ReasoningCardState.Expanded
    else -> current
}

internal enum class ReasoningLabelMode {
    Timing, SummaryPreview, SummaryHidden,
}

/** A public summary is not a stream of raw reasoning. Show its content rather than a timer. */
internal fun reasoningLabelMode(
    type: ReasoningType,
    state: ReasoningCardState,
    showThinking: Boolean,
): ReasoningLabelMode = when {
    type != ReasoningType.SUMMARY_TEXT || state == ReasoningCardState.Expanded -> ReasoningLabelMode.Timing
    showThinking -> ReasoningLabelMode.SummaryPreview
    else -> ReasoningLabelMode.SummaryHidden
}

/** Keep the rolling preview bounded without changing the provider's stored text. */
internal fun summaryPreviewTail(text: String, maxChars: Int = 1200): String {
    if (maxChars <= 0) return ""
    val value = text.trim()
    if (value.length <= maxChars) return value
    var start = value.length - maxChars
    if (value[start].isLowSurrogate()) start++
    return value.substring(start)
}


/** A short preview still needs a readable center. Stops must be finite and ordered. */
internal fun reasoningFadeFraction(heightPx: Float, fadeHeightPx: Float): Float =
    if (!heightPx.isFinite() || heightPx <= 0f || !fadeHeightPx.isFinite() || fadeHeightPx <= 0f) 0f
    else (fadeHeightPx / heightPx).coerceIn(0f, 0.25f)
