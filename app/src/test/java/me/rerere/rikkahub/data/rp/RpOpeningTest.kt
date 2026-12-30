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

    @Test fun selectedGreetingSurvivesNameOnlySaveAndLegacyReload() {
        val candidates = card.copy(firstMessage = "hello {{user}} {{char}}",
            alternateGreetings = listOf("", "same {{user}} {{char}}", "same {{user}} {{char}}") +
                (4..12).map { "greeting $it {{user}} {{char}}" })
        val original = rp.withCard(candidates).copy(profile = RpProfile(user = "OLD", character = "CHAR"))
        val started = empty.withRpDraft(original, emptyList())
        val slots = original.openingMessages().withIndex().filter { it.value.isNotBlank() }
        for ((position, slot) in slots.withIndex()) {
            val node = started.messageNodes.single()
            // Simulate a persisted 205/early-206 snapshot with stale openingIndex.
            val legacy = started.copy(messageNodes = listOf(node.copy(selectIndex = position)))
            val renamed = original.copy(profile = original.profile.copy(user = "NEW", character = "OTHER"))
            val direct = legacy.withRpDraft(renamed, emptyList())
            assertEquals("legacy slot ${slot.index}", slot.index, direct.config!!.rp.openingIndex)
            assertEquals(renamed.openingMessages()[slot.index], direct.currentMessages.single().toText())
            val swiped = started.selectBranch(node.id, position)
            assertEquals(slot.index, swiped.config!!.rp.openingIndex)
            val persisted = me.rerere.rikkahub.utils.JsonInstant.decodeFromString<Conversation>(
                me.rerere.rikkahub.utils.JsonInstant.encodeToString(swiped))
            val changed = persisted.withRpDraft(persisted.config!!.rp.copy(profile = renamed.profile), emptyList())
            assertEquals(slot.index, changed.config!!.rp.openingIndex)
            assertEquals(renamed.openingMessages()[slot.index], changed.currentMessages.single().toText())
            // A genuinely different editor-selected choice wins over the old swipe.
            val target = slots[(position + 1) % slots.size].index
            val explicit = changed.withRpDraft(changed.config!!.rp.copy(openingIndex = target), emptyList())
            assertEquals(target, explicit.config!!.rp.openingIndex)
            assertEquals(renamed.openingMessages()[target], explicit.currentMessages.single().toText())
        }
    }

    @Test fun invalidSwipeAndRemovedAlternativesDoNotRestoreOrMisselect() {
        val started = empty.withRpDraft(rp, emptyList())
        val node = started.messageNodes.single()
        assertEquals(started, started.selectBranch(node.id, -1))
        assertEquals(started, started.selectBranch(node.id, node.messages.size))
        val selected = started.selectBranch(node.id, 2)
        val reduced = selected.deleteMessage(node.messages[0].id)!!
        assertEquals(node.messages[2].id, reduced.currentMessages.single().id)
        val renamed = reduced.withRpDraft(reduced.config!!.rp.copy(profile = rp.profile.copy(user = "new")), emptyList())
        assertEquals(reduced.messageNodes, renamed.messageNodes)
        val single = reduced.deleteMessage(reduced.messageNodes.single().messages.first().id)!!
        assertEquals(single.messageNodes, single.withRpDraft(single.config!!.rp.copy(profile = rp.profile.copy(user = "next")), emptyList()).messageNodes)
        // Recovery on switching to a short card is an explicit replacement, not an index leak.
        val short = selected.withRpDraft(selected.config!!.rp.withCard(card.copy(firstMessage = "short", alternateGreetings = emptyList())), emptyList())
        assertEquals(listOf("short"), short.currentMessages.map { it.toText() })
        assertEquals(0, short.config!!.rp.openingIndex)
    }


    @Test fun blankOrInvalidChoiceOnExistingOpeningFailsWithoutOverwritingAndCanRetry() {
        val started = empty.withRpDraft(rp, emptyList())
        val before = started.currentMessages.single()
        assertTrue(runCatching { started.withRpDraft(rp.copy(openingIndex = 2), emptyList()) }.isFailure)
        assertTrue(runCatching { started.withRpDraft(rp.copy(openingIndex = 99), emptyList()) }.isFailure)
        assertEquals(before, started.currentMessages.single())
        assertEquals("two", started.withRpDraft(rp.copy(openingIndex = 3), emptyList()).currentMessages.single().toText())
        val noGreeting = empty.withRpDraft(rp.copy(openingIndex = 2), emptyList())
        assertTrue(noGreeting.currentMessages.isEmpty())
    }

}
