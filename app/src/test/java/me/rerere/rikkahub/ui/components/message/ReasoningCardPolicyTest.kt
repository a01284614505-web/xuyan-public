package me.rerere.rikkahub.ui.components.message

import org.junit.Assert.assertEquals
import org.junit.Test

class ReasoningCardPolicyTest {
    @Test fun turningOffAutomaticDisplayStopsPreviewEvenAtCompletion() {
        for (loading in listOf(true, false)) {
            assertEquals(ReasoningCardState.Collapsed,
                resolveReasoningCardState(ReasoningCardState.Preview, loading, false, false))
        }
        assertEquals(ReasoningCardState.Expanded,
            resolveReasoningCardState(ReasoningCardState.Expanded, true, false, false))
    }

    @Test fun `summary first shown after completion respects disabled auto close`() {
        assertEquals(ReasoningCardState.Expanded, initialReasoningCardState(false, true, false))
    }

    @Test fun `finished summary respects automatic close and disabled automatic display`() {
        assertEquals(ReasoningCardState.Collapsed, initialReasoningCardState(false, true, true))
        assertEquals(ReasoningCardState.Collapsed, initialReasoningCardState(false, false, false))
    }

    @Test fun `streaming state and completion preserve the existing preferences`() {
        assertEquals(ReasoningCardState.Preview, initialReasoningCardState(true, true, true))
        assertEquals(ReasoningCardState.Collapsed, initialReasoningCardState(true, false, false))
        assertEquals(ReasoningCardState.Expanded, resolveReasoningCardState(ReasoningCardState.Preview, false, true, false))
        assertEquals(ReasoningCardState.Collapsed, resolveReasoningCardState(ReasoningCardState.Preview, false, true, true))
    }
}

class PublicSummaryDisplayTest {
    @Test fun `summary preview replaces timer until explicitly expanded`() {
        val type = me.rerere.ai.ui.ReasoningType.SUMMARY_TEXT
        assertEquals(ReasoningLabelMode.SummaryPreview, reasoningLabelMode(type, ReasoningCardState.Preview, true))
        assertEquals(ReasoningLabelMode.SummaryPreview, reasoningLabelMode(type, ReasoningCardState.Collapsed, true))
        assertEquals(ReasoningLabelMode.Timing, reasoningLabelMode(type, ReasoningCardState.Expanded, true))
    }
    @Test fun `hidden summary remains hidden until opened`() {
        val type = me.rerere.ai.ui.ReasoningType.SUMMARY_TEXT
        assertEquals(ReasoningLabelMode.SummaryHidden, reasoningLabelMode(type, ReasoningCardState.Collapsed, false))
        assertEquals(ReasoningLabelMode.Timing, reasoningLabelMode(type, ReasoningCardState.Expanded, false))
    }
    @Test fun `full reasoning always retains timing and existing title behavior`() {
        for (state in ReasoningCardState.entries) {
            assertEquals(ReasoningLabelMode.Timing, reasoningLabelMode(me.rerere.ai.ui.ReasoningType.REASONING_TEXT, state, true))
        }
    }
    @Test fun `rolling text uses latest characters and not a partial surrogate`() {
        assertEquals("新摘要", summaryPreviewTail("旧摘要 新摘要", 3))
        assertEquals("末", summaryPreviewTail("a😀末", 2))
        assertEquals("😀末", summaryPreviewTail("a😀末", 3))
        assertEquals("", summaryPreviewTail("  "))
    }
}


class ReasoningFadeTest {
    @Test fun shortAndEmptyPreviewProducesFiniteOrderedStops() {
        assertEquals(0.25f, reasoningFadeFraction(20f, 64f), 0f)
        assertEquals(0.125f, reasoningFadeFraction(512f, 64f), 0f)
        assertEquals(0f, reasoningFadeFraction(0f, 64f), 0f)
        assertEquals(0f, reasoningFadeFraction(Float.NaN, 64f), 0f)
        assertEquals(0f, reasoningFadeFraction(100f, Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, reasoningFadeFraction(100f, -10f), 0f)
    }
}
