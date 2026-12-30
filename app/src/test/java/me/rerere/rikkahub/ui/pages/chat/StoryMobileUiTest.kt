package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.rp.*
import me.rerere.rikkahub.ui.components.message.storyAssistantBubble
import me.rerere.rikkahub.ui.components.message.storyMenuEnabled
import org.junit.Assert.*
import org.junit.Test

class StoryMobileUiTest {
    @Test fun proseModeAndMenuRespectGlobalSettingsAndBusyState() {
        assertTrue(storyAssistantBubble(false, true))
        assertFalse(storyAssistantBubble(true, true))
        assertFalse(storyAssistantBubble(false, false))
        assertFalse(storyAssistantBubble(true, false))
        assertTrue(storyMenuEnabled(true, true, false))
        assertFalse(storyMenuEnabled(false, true, false))
        assertFalse(storyMenuEnabled(true, false, false))
        assertFalse(storyMenuEnabled(true, true, true))
    }

    @Test fun reorderKeepsEveryOriginalIndexIncludingCrossPageAndDuplicateRows() {
        val original = (0 until 20000).toList()
        val moved = moveWorldRowOrder(original, 1, 19999)
        assertEquals(1, moved.last())
        assertEquals(original, moved.sorted())
        assertEquals(original, moveWorldRowOrder(moved, 19999, 1))
        assertSame(original, moveWorldRowOrder(original, 0, -1))
        assertSame(original, moveWorldRowOrder(original, 20, 20))
    }

    @Test fun replacingCardLeavesPresetWorldAndConversationGrantsAlone() {
        val oldCard = RpCardImporter.importCard("""{"name":"Original","description":"old"}""".toByteArray())
        val newCard = RpCardImporter.importCard("""{"name":"Replacement","description":"new"}""".toByteArray())
        for (enabled in listOf(false, true)) {
            val initial = RpConfig(
                enabled = enabled,
                preset = basicRpPreset(),
                card = oldCard,
                profile = oldCard.profile.copy(user = "user", persona = "persona"),
                world = RpWorld("bound", emptyList(), enabled = true, cardBound = false),
                extensions = RpExtensions(askUserConversation = "session", presetSampling = true,
                    bindings = mapOf("key" to "value"), repliesEnabled = true),
                requestBudgetOverride = 48000,
                requestBudgetStrictOverride = true,
                responsesMergeSystems = true,
                useCardSystemPrompt = true,
                useCardPostHistoryInstructions = true,
            )
            val result = initial.withCard(newCard)
            assertEquals(enabled, result.enabled)
            assertEquals(initial.preset, result.preset)
            assertEquals(initial.world, result.world)
            assertEquals(initial.extensions, result.extensions)
            assertEquals(initial.requestBudgetOverride, result.requestBudgetOverride)
            assertEquals(initial.requestBudgetStrictOverride, result.requestBudgetStrictOverride)
            assertEquals(initial.responsesMergeSystems, result.responsesMergeSystems)
            assertEquals("user", result.profile.user)
            assertEquals("persona", result.profile.persona)
            assertEquals("Replacement", result.profile.character)
            assertFalse(result.useCardSystemPrompt)
            assertFalse(result.useCardPostHistoryInstructions)
        }
    }
}
