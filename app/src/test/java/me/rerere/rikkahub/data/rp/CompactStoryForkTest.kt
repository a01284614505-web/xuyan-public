package me.rerere.rikkahub.data.rp

import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.fork
import me.rerere.rikkahub.data.model.deleteMessage
import me.rerere.rikkahub.data.model.insertContextCheckpoint
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CompactStoryForkTest {
    @Test fun selectedStateAndSummarySurviveRoundTripWithoutOriginalsOrFutureTurns() {
        val variables = JsonObject(mapOf("turn" to JsonPrimitive(3)))
        val old = UIMessage.user("old").copy(role = MessageRole.ASSISTANT, rpMvuInteractiveState = variables)
        val summary = UIMessage.user("summary").copy(isContextCheckpoint = true)
        val last = UIMessage.user("last")
        val later = UIMessage.user("future")
        val initial = RpConfig(enabled = true, extensions = RpExtensions(mvu = RpMvuOptions(enabled = true)))
        val state = TavernRuntimeState(initialized = setOf("ready"))
        val prefix = listOf(old)
        val rp = initial.withTavernCheckpoint(initial.tavernHistory(prefix), 1, state)
            .withPresetMacroCheckpoint(prefix, initial.presetMacroKey(), mapOf("place" to "north"))
        val all = listOf(old, summary, last, later)
        val original = Conversation(assistantId = Uuid.random(), messageNodes = all.map { it.toMessageNode() },
            config = ConversationConfig(rp = rp))
        val compact = original.fork(last.id, emptySet(), compact = true) { error("unexpected file") }!!
            .restoreCompactStory(prefix)
        val restored = Json.decodeFromString<Conversation>(Json.encodeToString(compact))
        val messages = restored.currentMessages
        assertEquals(listOf(summary.id, last.id), messages.map { it.id })
        val saved = restored.config!!.rp
        assertEquals(state, saved.tavernCheckpoint(saved.tavernHistory(messages))?.state)
        assertEquals("north", saved.presetMacroState(messages)["place"])
        assertEquals(variables, RpMvu.replay(saved, messages).currentData["stat_data"])
        val deleted = checkNotNull(restored.deleteMessage(summary.id))
        val branch = checkNotNull(deleted.fork(last.id, emptySet()) { it })
        val again = checkNotNull(branch.insertContextCheckpoint(branch.messageNodes.last().id, "second"))
        val second = again.currentMessages.last()
        val twice = checkNotNull(again.fork(second.id, emptySet(), compact = true) { it })
            .restoreCompactStory(branch.currentMessages)
        for (stage in listOf(deleted, branch, twice, checkNotNull(twice.deleteMessage(second.id)))) {
            val loaded = Json.decodeFromString<Conversation>(Json.encodeToString(stage))
            assertEquals(variables, RpMvu.replay(loaded.config!!.rp, loaded.currentMessages).currentData["stat_data"])
        }
        assertNull(original.config!!.rp.compactMvuBaseline)
        assertEquals(all, original.currentMessages)
        assertEquals(all.take(3), original.fork(last.id, emptySet()) { it }!!.currentMessages)
        val stale = original.copy(messageNodes = listOf(old, summary.copy(contextCheckpointStale = true), last)
            .map { it.toMessageNode() })
        assertNull(stale.fork(last.id, emptySet(), compact = true) { it })
    }
}
