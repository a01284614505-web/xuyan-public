package me.rerere.rikkahub.data.rp

import kotlin.uuid.Uuid
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.*
import org.junit.Assert.*
import org.junit.Test

class RpOpeningTest {
    private val card = RpCardImporter.importCard("""{"name":"A","first_mes":"hello","alternate_greetings":["one","","two"]}""".toByteArray())
    private val rp = RpConfig(enabled = true).withCard(card)
    private val empty = Conversation(assistantId = Uuid.random(), messageNodes = emptyList(), config = ConversationConfig())

    @Test fun explicitSaveWorksOnPersistedEmptyConversation() {
        assertTrue(empty.withRpConfig(rp).messageNodes.isEmpty())
        val saved = empty.withRpDraft(rp, emptyList())
        assertEquals(3, saved.messageNodes.single().messages.size)
        val next = saved.withRpDraft(rp.copy(openingIndex = 3), emptyList())
        assertEquals("two", next.currentMessages.single().toText())
        assertEquals(saved.messageNodes.single().messages, next.messageNodes.single().messages)
        assertEquals(next, next.withRpDraft(next.config!!.rp, emptyList()))
        assertTrue(next.copy(messageNodes = emptyList()).withRpDraft(rp, emptyList()).messageNodes.isEmpty())
    }

    @Test fun neverRewritesStoryOrEditedOpening() {
        val saved = empty.withRpDraft(rp, emptyList())
        val history = saved.updateCurrentMessages(saved.currentMessages + UIMessage.user("hello"))
        val changed = rp.withCard(card.copy(firstMessage = "new"))
        assertEquals(history.messageNodes, history.withRpDraft(changed, emptyList()).messageNodes)
        val edited = saved.copy(messageNodes = listOf(MessageNode(messages = listOf(UIMessage.assistant("my edit")))))
        assertEquals(edited.messageNodes, edited.withRpDraft(changed, emptyList()).messageNodes)
        assertEquals("new", saved.withRpDraft(changed, emptyList()).currentMessages.single().toText())
    }

    @Test fun assistantKeepsAlternativesAsOneTurn() {
        val preset = listOf(UIMessage.assistant("hello"))
        val ordinary = empty.copy(newConversation = true).withAssistantGreetings(rp.copy(enabled = false), preset)
        assertEquals(3, ordinary.messageNodes.single().messages.size)
        assertEquals(preset, ordinary.currentMessages)
        assertFalse(ordinary.config!!.rp.enabled)
    }

    @Test fun blankPrimaryDefaultsToFirstUsableAlternative() {
        val imported = rp.withCard(card.copy(firstMessage = ""))
        assertEquals(1, imported.openingIndex)
        assertEquals("one", empty.withRpDraft(imported, emptyList()).currentMessages.single().toText())
    }
}
