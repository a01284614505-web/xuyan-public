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

    @Test fun mp3AndEditingUseTwoRowFallbackWithoutLosingButtons() {
        assertFalse(layout(width = 240f).compact)
        assertFalse(layout(width = 280f, loading = true).compact)
        assertFalse(layout(editing = true, draft = true).compact)
        assertTrue(layout(editing = true, draft = true).showSend)
        assertTrue(layout(width = 300f).compact)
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
        assertFalse(layout(width = 320f, quick = true).compact)
        assertFalse(layout(width = 320f, quick = true, draft = true, loading = true).compact)
        assertTrue(layout(width = 348f, quick = true).compact)
        assertFalse(layout(width = 340f, fontScale = 2f).compact)
        assertTrue(layout(width = 364f, fontScale = 2f).compact)
        assertFalse(layout(width = 380f, quick = true, fontScale = 2f).compact)
        assertTrue(layout(width = 412f, quick = true, fontScale = 2f).compact)
        assertTrue(layout(width = 320f, fontScale = Float.NaN).compact)
    }
}
