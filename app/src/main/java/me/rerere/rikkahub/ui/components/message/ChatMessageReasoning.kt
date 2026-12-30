package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.extractThinkingTitle
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@Stable
private class ReasoningState(
    val scrollState: ScrollState,
    initialDuration: Duration,
    initialExpandState: ReasoningCardState,
) {
    var expandState by mutableStateOf(initialExpandState)
    var duration by mutableStateOf(initialDuration)

    fun onExpandedChange(nextExpanded: Boolean, loading: Boolean) {
        expandState = if (loading) {
            if (nextExpanded) ReasoningCardState.Expanded else ReasoningCardState.Preview
        } else {
            if (nextExpanded) ReasoningCardState.Expanded else ReasoningCardState.Collapsed
        }
    }
}

@Composable
private fun rememberReasoningState(reasoning: UIMessagePart.Reasoning): Pair<ReasoningState, Boolean> {
    val settings = LocalSettings.current
    val loading = reasoning.finishedAt == null
    val scrollState = rememberScrollState()
    val showThinking = settings.displaySetting.showThinkingContent
    val autoCloseThinking = settings.displaySetting.autoCloseThinking

    val state = remember(reasoning.createdAt) {
        ReasoningState(
            scrollState = scrollState,
            initialDuration = reasoning.finishedAt?.let { it - reasoning.createdAt }
                ?: (Clock.System.now() - reasoning.createdAt),
            initialExpandState = initialReasoningCardState(loading, showThinking, autoCloseThinking),
        )
    }

    // React to the loading transition, not every summary snapshot. A late provider
    // correction must not collapse a card the reader has already opened manually.
    LaunchedEffect(loading, showThinking, autoCloseThinking) {
        state.expandState = resolveReasoningCardState(
            state.expandState, loading, showThinking, autoCloseThinking
        )
    }
    LaunchedEffect(reasoning.reasoning, loading) {
        if (loading) scrollState.animateScrollTo(scrollState.maxValue)
    }

    val showTimer = reasoning.reasoningType != ReasoningType.SUMMARY_TEXT ||
        state.expandState == ReasoningCardState.Expanded
    LaunchedEffect(loading, showTimer) {
        if (loading && showTimer) {
            while (isActive) {
                state.duration = (reasoning.finishedAt ?: Clock.System.now()) - reasoning.createdAt
                delay(50)
            }
        } else if (!loading) {
            state.duration = (reasoning.finishedAt ?: reasoning.createdAt) - reasoning.createdAt
        }
    }

    return state to loading
}

@Composable
private fun ReasoningContent(
    reasoning: UIMessagePart.Reasoning,
    assistant: Assistant?,
    expandState: ReasoningCardState,
    scrollState: ScrollState,
    fadeHeight: Float,
    loading: Boolean,
) {
    val isPreview = expandState == ReasoningCardState.Preview
    val fontSizeRatio = LocalSettings.current.displaySetting.fontSizeRatio
    val bodySmall = MaterialTheme.typography.bodySmall
    val reasoningTextStyle = bodySmall.copy(
        fontSize = bodySmall.fontSize * fontSizeRatio,
        lineHeight = bodySmall.lineHeight * fontSizeRatio,
        fontFamily = LocalTextStyle.current.fontFamily,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .let { contentModifier ->
                if (isPreview) {
                    contentModifier
                        .graphicsLayer { alpha = 0.99f }
                        .drawWithCache {
                            val fade = reasoningFadeFraction(size.height, fadeHeight)
                            // Zero-height layout and short one-line previews must never
                            // generate NaN, out-of-range or reverse-ordered gradient stops.
                            val brush = if (fade > 0f) Brush.verticalGradient(
                                startY = 0f,
                                endY = size.height,
                                colorStops = arrayOf(
                                    0.0f to Color.Transparent,
                                    fade to Color.Black,
                                    (1f - fade) to Color.Black,
                                    1.0f to Color.Transparent
                                )
                            ) else null
                            onDrawWithContent {
                                drawContent()
                                if (brush != null) drawRect(
                                    brush = brush,
                                    size = Size(size.width, size.height),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        }
                        .heightIn(max = 100.dp)
                        .verticalScroll(scrollState)
                } else {
                    contentModifier
                }
            }
    ) {
        val reasoningContent = @Composable {
            MarkdownBlock(
                content = reasoning.reasoning.replaceRegexes(
                    assistant = assistant,
                    scope = AssistantAffectScope.ASSISTANT,
                    visual = true,
                ),
                style = reasoningTextStyle,
                streaming = loading,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Markdown 由 BetterText 渲染，要用它自己的选择容器；生成中也可以选择
        SelectableContent {
            reasoningContent()
        }
    }
}

@Composable
fun ChainOfThoughtScope.ChatMessageReasoningStep(
    reasoning: UIMessagePart.Reasoning,
    model: Model?,
    assistant: Assistant?,
    fadeHeight: Float = 64f,
    collapsedAdaptiveWidth: Boolean = false,
) {
    val (state, loading) = rememberReasoningState(reasoning)
    val malformedTransport = reasoning.metadata?.containsKey(
        me.rerere.rikkahub.data.ai.transformers.MALFORMED_THINK_TAG
    ) == true
    val showThinking = LocalSettings.current.displaySetting.showThinkingContent
    val isSummary = reasoning.reasoningType == ReasoningType.SUMMARY_TEXT
    val labelMode = reasoningLabelMode(reasoning.reasoningType, state.expandState, showThinking)
    val thinkingTitle = if (isSummary || malformedTransport) null else reasoning.reasoning.extractThinkingTitle()
    val showThinkingTitle = loading && thinkingTitle != null
    val chatFontFamily = LocalTextStyle.current.fontFamily

    ControlledChainOfThoughtStep(
        expanded = !malformedTransport && state.expandState == ReasoningCardState.Expanded,
        onExpandedChange = {
            if (malformedTransport) Unit
            else if (isSummary && !it && !showThinking) {
                state.expandState = ReasoningCardState.Collapsed
            } else {
                state.onExpandedChange(it, loading)
            }
        },
        icon = {
            Icon(
                imageVector = HugeIcons.Idea01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.secondary,
            )
        },
        label = {
            if (malformedTransport) {
                Text("推理标签不完整，已与正文隔离", style = MaterialTheme.typography.titleSmall)
            } else if (labelMode == ReasoningLabelMode.SummaryPreview) {
                SummaryPreviewLabel(reasoning, assistant, loading)
            } else if (labelMode == ReasoningLabelMode.SummaryHidden) {
                Text(
                    text = stringResource(R.string.reasoning_public_summary),
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = chatFontFamily),
                    color = MaterialTheme.colorScheme.secondary,
                )
            } else if (showThinkingTitle) {
                ReasoningTitle(title = thinkingTitle!!)
            } else {
                Text(
                    text = stringResource(
                        R.string.deep_thinking_seconds,
                        state.duration.toDouble(DurationUnit.SECONDS).toFloat()
                    ),
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = chatFontFamily),
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.shimmer(isLoading = loading),
                )
            }
        },
        extra = {
            if (showThinkingTitle && state.duration > 0.seconds) {
                Text(
                    text = state.duration.toString(DurationUnit.SECONDS, 1),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = chatFontFamily),
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.shimmer(isLoading = loading),
                )
            }
        },
        collapsedAdaptiveWidth = collapsedAdaptiveWidth && labelMode != ReasoningLabelMode.SummaryPreview,
        contentVisible = !malformedTransport && (if (isSummary) state.expandState == ReasoningCardState.Expanded
            else state.expandState != ReasoningCardState.Collapsed),
        content = {
            if (!malformedTransport) ReasoningContent(
                reasoning = reasoning,
                assistant = assistant,
                expandState = state.expandState,
                scrollState = state.scrollState,
                fadeHeight = fadeHeight,
                loading = loading,
            )
        },
    )
}


/** Compact, bounded, rolling text; no animated timer or duplicate summary body. */
@Composable
private fun SummaryPreviewLabel(
    reasoning: UIMessagePart.Reasoning,
    assistant: Assistant?,
    loading: Boolean,
) {
    val text = summaryPreviewTail(reasoning.reasoning.replaceRegexes(
        assistant = assistant,
        scope = AssistantAffectScope.ASSISTANT,
        visual = true,
    ))
    val scroll = rememberScrollState()
    val fontSizeRatio = LocalSettings.current.displaySetting.fontSizeRatio
    val style = MaterialTheme.typography.bodySmall
    LaunchedEffect(text, scroll.maxValue) {
        // A layout pass may update maxValue after the chunk has arrived.
        scroll.scrollTo(scroll.maxValue)
    }
    Text(
        text = if (text.isBlank()) stringResource(R.string.reasoning_public_summary) else text,
        style = style.copy(
            fontFamily = LocalTextStyle.current.fontFamily,
            fontSize = style.fontSize * fontSizeRatio,
            lineHeight = style.lineHeight * fontSizeRatio,
        ),
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 56.dp)
            .verticalScroll(scroll)
            .then(if (text.isBlank()) Modifier.shimmer(isLoading = loading) else Modifier),
    )
}

@Composable
private fun ReasoningTitle(title: String) {
    val chatFontFamily = LocalTextStyle.current.fontFamily
    AnimatedContent(
        targetState = title,
        transitionSpec = {
            (slideInVertically { height -> height } + fadeIn()).togetherWith(
                slideOutVertically { height -> -height } + fadeOut()
            )
        }
    ) {
        Text(
            text = it,
            style = MaterialTheme.typography.titleSmall.copy(fontFamily = chatFontFamily),
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .shimmer(true),
        )
    }
}
