package me.rerere.rikkahub.ui.pages.setting

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.service.companion.CompanionOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.uuid.Uuid

class DedicatedCompanionBindingTest {
    private val assistant = Assistant(
        name = "Ordinary",
        presetMessages = listOf(UIMessage.assistant("Do not copy this greeting")),
    )
    private val other = Assistant(name = "Other")
    private val settings = Settings(assistants = listOf(assistant, other), assistantId = other.id, providers = emptyList())

    @Test
    fun createsEmptyNormalConversationForExplicitlySelectedAssistant() {
        val conversation = DedicatedCompanionBinding.newDedicated(assistant, settings, "Companion")
        assertEquals(assistant.id, conversation.assistantId)
        assertEquals("Companion", conversation.title)
        assertTrue(conversation.messageNodes.isEmpty())
        assertFalse(conversation.isolatedStory)
        assertFalse(checkNotNull(conversation.config).rp.enabled)
        assertFalse(conversation.newConversation)
        assertEquals(other.id, settings.assistantId)
        assertNotEquals(conversation.id, DedicatedCompanionBinding.newDedicated(assistant, settings, "Companion").id)
    }

    @Test
    fun neverTreatsOtherConversationsAsTheDedicatedTarget() {
        val fixed = DedicatedCompanionBinding.newDedicated(assistant, settings, "Companion")
        val binding = CompanionOptions(
            eventDriven = true, dedicatedConversationId = fixed.id.toString(), dedicatedAssistantId = assistant.id.toString(),
        )
        assertTrue(DedicatedCompanionBinding.matches(binding, fixed, settings))
        assertFalse(DedicatedCompanionBinding.matches(binding.copy(eventDriven = false), fixed, settings))
        assertFalse(DedicatedCompanionBinding.matches(binding, fixed.copy(id = Uuid.random()), settings))
        assertFalse(DedicatedCompanionBinding.matches(binding, fixed.copy(assistantId = other.id), settings))
        assertFalse(DedicatedCompanionBinding.matches(binding, fixed, settings.copy(assistants = listOf(other))))
        assertFalse(DedicatedCompanionBinding.matches(binding, fixed, settings.copy(
            assistants = listOf(assistant.copy(rp = RpConfig(enabled = true)), other),
        )))
    }

    @Test
    fun rpAndFormerStoriesCannotBeBoundOrOpened() {
        val fixed = DedicatedCompanionBinding.newDedicated(assistant, settings, "Companion")
        val binding = CompanionOptions(
            eventDriven = true, dedicatedConversationId = fixed.id.toString(), dedicatedAssistantId = assistant.id.toString(),
        )
        assertFalse(DedicatedCompanionBinding.matches(binding, fixed.copy(config = ConversationConfig(rp = RpConfig(enabled = true))), settings))
        assertFalse(DedicatedCompanionBinding.matches(binding, fixed.copy(config = ConversationConfig(wasStory = true)), settings))
        val rpAssistant = assistant.copy(rp = RpConfig(enabled = true))
        assertThrows(IllegalArgumentException::class.java) {
            DedicatedCompanionBinding.newDedicated(rpAssistant, settings.copy(assistants = listOf(rpAssistant)), "Companion")
        }
    }
}
