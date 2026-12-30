package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.*
import me.rerere.ai.ui.*
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.model.*
import me.rerere.rikkahub.data.rp.*
import me.rerere.rikkahub.service.FakeConversationStore
import me.rerere.rikkahub.service.ConversationSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random
import kotlin.uuid.Uuid

class HybridWorkflowTest {
    @get:Rule val folder = TemporaryFolder()
    private val json = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Iris","description":"writer","first_mes":"hello","system_prompt":"BLOCKED","extensions":{"tavern_helper":{"scripts":[{"name":"BLOCKED"}]}}}}"""
    private val reply = UIMessage.assistant("```json\n$json\n```").copy(finishedAt = LocalDateTime(2026, 1, 1, 1, 1))
    private val owner = Assistant(localTools = listOf(LocalToolOption.AskUser, LocalToolOption.JavascriptEngine))
    private val source = Conversation(assistantId = owner.id, messageNodes = listOf(
        MessageNode(messages = listOf(UIMessage.user("write a card"))),
        MessageNode(messages = listOf(reply, UIMessage.assistant("other"))),
    ), config = ConversationConfig(workspaceId = Uuid.random(), enableWebSearch = true))
    private val model = Model(modelId = "synthetic", abilities = listOf(ModelAbility.TOOL))

    @Test fun selectedCopyThenStoryThenWriterThenKnowledge() = runBlocking {
        val library = RpCardLibrary(folder.root)
        val original = source.currentMessages
        val text = checkNotNull(original.last().cardText())
        val edited = reviewCardMessage(text.replace("Iris", "June")).first
        val confirmation = RpImportConfirmation(HybridCardReview(edited, "review", false), source)
        val store = FakeConversationStore()
        repeat(2) {
            val selected = confirmation.consume(source)?.validatedCard() ?: return@repeat
            assertEquals(CardStatus.ADDED, library.insert(selected).status)
            store.write(null, source.newCardChat(selected, CardAction.STORY, emptySet()))
        }
        val card = library.preview(library.list().first.single().id)
        assertEquals("June", card.profile.character)
        val story = store.writes.single().second
        assertNotEquals(source.id, story.id)
        assertEquals("hello", story.currentMessages.single().toText())
        assertEquals("June", story.config!!.rp.profile.character)
        assertNull(story.config!!.workspaceId)
        assertFalse(story.config!!.enableWebSearch)
        assertTrue(story.config!!.rp.extensions.tavernScripts.isEmpty())
        assertFalse(story.config!!.rp.useCardSystemPrompt)
        assertTrue(isolatedTools(story, model, owner).isEmpty())
        val writer = story.newCardChat(card, CardAction.WRITE, owner.localTools.toSet())
        assertTrue(writer.isolatedStory && writer.currentMessages.isEmpty())
        assertFalse(writer.config!!.rp.enabled)
        assertNull(writer.config!!.rp.preset)
        assertTrue(isolatedTools(writer.copy(id = Uuid.random()), model, owner).isEmpty())
        assertNull(writer.copy(assistantId = Uuid.random()).validWritingIdentity())
        assertNull(writer.copy(config = writer.config!!.copy(rp = story.config!!.rp)).validWritingIdentity())
        assertFalse(story.canBindChatWorld())
        assertTrue(writer.canBindChatWorld())
        assertTrue(isolatedTools(writer, model, owner.copy(localTools = emptyList())).isEmpty())
        assertTrue(isolatedTools(writer, model.copy(persistentReasoning = true), owner).isEmpty())
        assertTrue(isolatedTools(story.newCardChat(card, CardAction.WRITE, emptySet()), model, owner).isEmpty())
        val requests = mutableListOf<Pair<List<UIMessage>, List<String>>>()
        val provider = object : Provider<ProviderSetting> {
            override suspend fun listModels(providerSetting: ProviderSetting) = listOf(model)
            override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): TextGenerationResult {
                requests += messages to params.tools.map { it.name }
                return TextGenerationResult(id = "fake", model = model.modelId, message = reply, finishReason = "stop")
            }
            override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): Flow<StreamChunk> = emptyFlow()
        }
        val history = listOf(UIMessage.user("kiwi"))
        provider.generateText(ProviderSetting.OpenAI(), writer.config!!.writing!!.writingRequest(history),
            TextGenerationParams(model = model, tools = isolatedTools(writer, model, owner)))
        assertEquals(listOf("ask_user"), requests.single().second)
        val identity = requests.single().first.first().toText()
        assertTrue("June" in identity && "writer" in identity && "BLOCKED" !in identity && "hello" !in identity)
        val raw = """{"entries":[{"keys":["kiwi"],"content":"green","enabled":true}]}"""
        val book = WorldImporter.parse(RpImportPreflight.world(Json.parseToJsonElement(raw)).first, "fruit").book
        for (enabled in listOf(true, false)) {
            provider.generateText(ProviderSetting.OpenAI(),
                history.withChatKnowledge(book.copy(enabled = enabled), RpProfile(), history), TextGenerationParams(model = model))
        }
        assertEquals(3, requests.size)
        assertTrue(requests[1].first.first().toText().endsWith("green"))
        assertEquals(history, requests[2].first)
        assertEquals(original, source.currentMessages)
        assertEquals("hello", story.currentMessages.single().toText())
    }

    @Test fun rejectAmbiguityAndUnfinishedMessages() {
        assertNull(reply.copy(finishedAt = null).cardText())
        assertNull(reply.copy(isSynthetic = true).cardText())
        assertTrue(runCatching { reviewCardMessage(checkNotNull(reply.copy(parts = reply.parts + reply.parts).cardText())) }.isFailure)
        assertEquals("Iris", reviewCardMessage("Here is the card:\n```json\n$json\n```\nDone.").first.profile.character)
        listOf(json + json, "```json\n$json\n```\n```json\n$json\n```", "note $json",
            """{"name":"wrong","entries":[]}""", """{"prompts":[]}""",
            json.replace("Iris", "A\",\"name\":\"B"),
            json.replace("\"name\"", "\"entries\":[],\"name\""),
            json.dropLast(1), " ".repeat(CARD_EDIT_LIMIT) + json,
        ).forEachIndexed { i, input ->
            assertTrue("case $i", runCatching { reviewCardMessage(input) }.isFailure)
        }
    }

    @Test fun actualWorldCommitRejectsStaleAndRollsBackFailedWrite() = runBlocking {
        val store = FakeConversationStore(source)
        val session = ConversationSession(source.id, source, this, store, {})
        session.initialize(load = { source })
        val book = RpWorld("test", listOf(WorldRow("fruit", "green", listOf("kiwi"), false, true, false, depth = 99)))
        store.beforeWrite = { error("synthetic write failure") }
        assertTrue(runCatching { session.commitChatWorld(source, book) { it } }.isFailure)
        assertNull(session.state.value.config!!.chatWorld)
        assertEquals(source, store.persisted)
        assertTrue(store.writes.isEmpty())

        store.beforeWrite = {}
        val latest = session.state.value
        session.commitChatWorld(latest, book) { it }
        assertEquals(book, store.persisted!!.config!!.chatWorld)
        assertEquals(source.currentMessages, store.persisted!!.currentMessages)
        assertTrue(runCatching { session.commitChatWorld(source, null) { it } }.isFailure)
        assertEquals(1, store.writes.size)
        val history = listOf(UIMessage.user("kiwi"))
        assertTrue(history.withChatKnowledge(book, RpProfile(), history).first().toText().endsWith("green"))
        assertEquals(history, history.withChatKnowledge(book.copy(enabled = false), RpProfile(), history))
    }

    @Test fun cancelledChangedOrRepeatedTicketNeverWritesTwice() {
        val seed = 20610
        val random = Random(seed)
        repeat(32) { round ->
            val ticket = RpImportConfirmation("June", source)
            var active = true
            repeat(8) { step ->
                val op = random.nextInt(4)
                val actual = when (op) {
                    0 -> { ticket.cancel(); null }
                    1 -> ticket.consume(source.copy(id = Uuid.random()))
                    2 -> ticket.consume(source.copy(messageNodes = source.messageNodes.dropLast(1)))
                    else -> ticket.consume(source)
                }
                assertEquals("seed=$seed round=$round step=$step", if (active && op == 3) "June" else null, actual)
                active = false
            }
        }
    }
}
