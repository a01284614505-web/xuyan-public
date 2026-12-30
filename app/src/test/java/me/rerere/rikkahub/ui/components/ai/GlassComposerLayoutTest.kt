package me.rerere.rikkahub.ui.components.ai

import org.junit.Assert.*
import org.junit.Test

class GlassComposerLayoutTest {
    private fun layout(
        width: Float = 350f, editing: Boolean = false, draft: Boolean = false,
        loading: Boolean = false, available: Boolean = true,
        recording: Boolean = false, voice: Boolean = false,
        quick: Boolean = false, fontScale: Float = 1f,
    ) = glassComposerLayout(width, editing, draft, loading, available, recording, voice, quick, fontScale)

    @Test fun shortStripFitsMeasuredTextAndExpandsBeforeWrapping() {
        // 341dp device minus outer/card spacing gives approximately 317dp.
        assertTrue(composerInlineFits(317f, 0f, 3, false))
        assertTrue(composerInlineFits(317f, 132f, 3, false))
        assertFalse(composerInlineFits(317f, 134f, 3, false))
        assertTrue(composerInlineFits(387f, 134f, 3, false))
        assertFalse(composerInlineFits(387f, Float.POSITIVE_INFINITY, 2, false))
        assertFalse(composerInlineFits(317f, 0f, 2, true))
        assertFalse(composerInlineFits(240f, 0f, 3, false))
    }

    @Test fun emptyComposerShowsMicInsteadOfDisabledSend() {
        assertEquals(GlassComposerLayout(true, true, false), layout())
        assertEquals(GlassComposerLayout(true, false, true), layout(available = false))
    }

    @Test fun draftAndGenerationAlwaysExposeSendOrStop() {
        assertEquals(GlassComposerLayout(true, false, true), layout(draft = true))
        assertEquals(GlassComposerLayout(true, true, true), layout(loading = true))
        assertEquals(GlassComposerLayout(true, false, true), layout(draft = true, loading = true))
    }

    @Test fun asrRecordingAndInCallHaveDistinctControls() {
        assertEquals(GlassComposerLayout(true, true, false), layout(recording = true, loading = true))
        assertEquals(GlassComposerLayout(true, false, true), layout(voice = true))
    }

    @Test fun narrowAndEditingUseSpaciousPaddingWithoutLosingButtons() {
        assertFalse(layout(width = 240f).densePadding)
        assertFalse(layout(width = 280f, loading = true).densePadding)
        assertFalse(layout(editing = true, draft = true).densePadding)
        assertTrue(layout(editing = true, draft = true).showSend)
        assertTrue(layout(width = 300f).densePadding)
    }

    @Test fun heightBudgetExpandsTypingAreaInsteadOfHardCappingAtTwoLines() {
        assertEquals(5, composerMaxLines(390f, 1f))
        assertEquals(7, composerMaxLines(500f, 1f))
        assertEquals(12, composerMaxLines(900f, 1f))
        assertEquals(2, composerMaxLines(200f, 1f))
        assertTrue(composerMaxLines(500f, 1.5f) < composerMaxLines(500f, 1f))
        assertEquals(1, composerMaxLines(80f, 1f))
    }
    @Test fun quickMessagesAndLargeTextReserveEditorRoomWithoutDraftRelayout() {
        assertFalse(layout(width = 320f, quick = true).densePadding)
        assertFalse(layout(width = 320f, quick = true, draft = true, loading = true).densePadding)
        assertTrue(layout(width = 348f, quick = true).densePadding)
        assertFalse(layout(width = 340f, fontScale = 2f).densePadding)
        assertTrue(layout(width = 364f, fontScale = 2f).densePadding)
        assertFalse(layout(width = 380f, quick = true, fontScale = 2f).densePadding)
        assertTrue(layout(width = 412f, quick = true, fontScale = 2f).densePadding)
        assertTrue(layout(width = 320f, fontScale = Float.NaN).densePadding)
    }
    @Test fun toolbarTargetsRemainReachableForDenseAndNarrowEditor() {
        for (width in listOf(240f, 280f, 320f, 360f)) {
            for (font in listOf(1f, 1.5f, 2f)) {
                val noDraft = layout(width = width, fontScale = font)
                val withDraft = layout(width = width, fontScale = font, draft = true)
                assertEquals(noDraft.densePadding, withDraft.densePadding)
                assertTrue(withDraft.showSend)
                assertTrue(layout(width = width, fontScale = font, loading = true).showSend)
                assertFalse(layout(width = width, fontScale = font, recording = true).showSend)
            }
        }
    }
}
