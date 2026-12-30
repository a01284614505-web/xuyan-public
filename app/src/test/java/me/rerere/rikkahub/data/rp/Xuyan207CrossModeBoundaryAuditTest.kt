package me.rerere.rikkahub.data.rp

import java.io.IOException
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.storyQuestionTools
import me.rerere.rikkahub.data.ai.subagents.SubagentSettings
import me.rerere.rikkahub.data.ai.subagents.canDelegateSubagents
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.selectBranch
import me.rerere.rikkahub.service.companion.*
import org.junit.Assert.*
import org.junit.Test

class Xuyan207CrossModeBoundaryAuditTest {
    @Test fun ordinaryStoryForkAndDisabledStoryKeepSeparateGrants() {
        val model = Model(modelId = "synthetic", abilities = listOf(ModelAbility.TOOL))
        val agent = SubagentSettings(enabled = true)
        val ordinary = Conversation.ofId(Uuid.random())
        val options = CompanionOptions(enabled = true, eventDriven = true,
            dedicatedConversationId = ordinary.id.toString(), dedicatedAssistantId = ordinary.assistantId.toString())
        val story = RpConfig(enabled = true, extensions = RpExtensions(askUserConversation = ordinary.id.toString()))
        val rp = ordinary.copy(config = ConversationConfig(rp = story))
        val fork = rp.copy(id = Uuid.random())
        val off = rp.copy(config = ConversationConfig(rp = story.copy(enabled = false), wasStory = true))
        for (chat in listOf(ordinary, rp, fork, off, ordinary)) {
            val questions = storyQuestionTools(chat, model).map { it.name }
            assertEquals(if (chat === rp) listOf("ask_user") else emptyList<String>(), questions)
            assertEquals(chat === ordinary, options.matchesDedicated(chat))
            assertEquals(chat === ordinary, canDelegateSubagents(agent, model, chat.isolatedStory))
            assertFalse(canDelegateSubagents(agent.copy(enabled = false), model, chat.isolatedStory))
        }
    }

    @Test fun cancelRegenerationRetryThenReceiveOldProviderAnswer() = runTest {
        val window = RpDiscussion()
        val story = RpConfig(enabled = true, profile = RpProfile(character = "Iris"))
        assertTrue(window.ask("route") { "old" })
        val old = window.turns.single()
        val started = CompletableDeferred<Unit>()
        val late = CompletableDeferred<String>()
        val first = async {
            window.ask(null) {
                started.complete(Unit)
                late.await()
            }
        }
        started.await()
        assertFalse(window.ask("double tap") { error("duplicate provider call") })
        window.cancel()
        assertTrue(runCatching { window.ask(null) { throw IOException("offline") } }.exceptionOrNull() is IOException)
        assertSame(old, window.turns.single())
        assertTrue(window.ask(null) {
            val request = discussionMessages(story, it)
            assertEquals("route", request.last().toText())
            assertFalse(request.any { message -> message.toText() == "old" })
            "east 🌿"
        })
        late.complete("west")
        assertFalse(first.await())
        assertNull(window.takeSelection(old, 0, 3))
        assertEquals("east", window.takeSelection(window.turns.single(), 0, 4))
        assertTrue(window.turns.isEmpty())
        assertFalse(window.ask("reopen") { error("closed") })
    }

    @Test fun switchStoryBranchAndReassembleWithoutLeakingWorldText() = runTest {
        val story = RpConfig(enabled = true, profile = RpProfile(character = "Iris"),
            world = RpWorld("map", listOf(WorldRow("key", "DOCK_DETAIL", listOf("码头"), false, true, true))))
        val node = Uuid.random()
        var chat = Conversation.ofId(Uuid.random()).upsertMessage(node, UIMessage.user("到码头"))
            .upsertMessage(node, UIMessage.user("去公园"))
        for (index in listOf(1, 0, 1, 0)) {
            chat = chat.selectBranch(node, index)
            val request = assembleRpRequest(story, chat.currentMessages).messages.map { it.toText() }
            assertEquals(index == 0, request.any { "DOCK_DETAIL" in it })
            assertFalse(request.any { (if (index == 0) "去公园" else "到码头") in it })
            assertEquals(2, chat.messageNodes.single().messages.size)
        }
    }

    @Test fun mixedFileWrongSlotThenConfirmOnlyAgainstOriginalDraft() {
        val text = """{"name":"Iris","description":"CARD_ONLY","entries":[{"content":"WORLD_ONLY"}],"qrList":[{"message":"QR_ONLY"}]}"""
        val root = RpImportPreflight.parse(text)
        assertTrue(runCatching { RpImportPreflight.scripts(root) }.isFailure)
        assertTrue(runCatching { RpImportPreflight.card(text.toByteArray(), batch = true) }.isFailure)
        val world = RpImportPreflight.world(root).first
        assertTrue("WORLD_ONLY" in world.toString())
        assertFalse("CARD_ONLY" in world.toString() || "QR_ONLY" in world.toString())
        val a = Uuid.random()
        val stale = RpImportConfirmation(world, a)
        assertNull(stale.consume(Uuid.random()))
        assertNull(stale.consume(a))
        val retry = RpImportConfirmation(world, a)
        assertEquals(world, retry.consume(a))
        assertNull(retry.consume(a))
        assertEquals("Iris", RpImportPreflight.card(text.toByteArray()).first.profile.character)
    }

    @Test fun utf8ImportBoundaryThenWrongSlotAndCorrectedRetry() {
        for (name in listOf("A", "星", "🌿", "e\u0301")) {
            val text = """{"name":"$name","description":"pilot"}"""
            val size = text.toByteArray().size
            assertThrows(IllegalArgumentException::class.java) { RpImportPreflight.parse(text, limit = size - 1) }
            val parsed = RpImportPreflight.parse(text, limit = size)
            assertTrue(runCatching { RpImportPreflight.world(parsed) }.isFailure)
            assertEquals(parsed, RpImportPreflight.parse(text, limit = size + 1))
            assertEquals(name, RpImportPreflight.card(text.toByteArray()).first.profile.character)
        }
    }

    @Test fun pastedWorldWithQuotedBracesSurvivesRepairAfterTruncationOrDuplicateKeys() {
        val good = """{"entries":[{"content":"} [ 🌾","keys":["field"]}]}"""
        val bad = listOf(good.dropLast(1), good.replace("]}", "}}"),
            good.replace("\"keys\"", "\"\\u006beys\":[],\"keys\""), "[]$good")
        for ((index, input) in bad.withIndex()) {
            assertTrue("invalid paste $index", runCatching { RpImportPreflight.parse(input) }.isFailure)
            val fixed = RpImportPreflight.parse("\uFEFF$good", maxDepth = 4)
            assertTrue("🌾" in RpImportPreflight.world(fixed).first.toString())
            assertTrue(runCatching { RpImportPreflight.parse(good, maxDepth = 3) }.isFailure)
        }
    }

    @Test fun companionConsentChangesAndStoryIsolationOnSameUserEvidence() {
        val target = Conversation.ofId(Uuid.random())
        val time = kotlinx.datetime.LocalDateTime(2026, 12, 10, 12, 0)
        val message = UIMessage.user("项目已经完成了，今天提交了").copy(createdAt = time)
        val source = Conversation.ofId(Uuid.random()).upsertMessage(Uuid.random(), message)
        val now = java.time.LocalDateTime.parse(time.toString()).atZone(java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli() + 1000
        val on = CompanionOptions(enabled = true, eventDriven = true, share = true, eventModeSince = now - 60000,
            dedicatedAssistantId = target.assistantId.toString(), dedicatedConversationId = target.id.toString())
        val digest = revise(source, null, now)
        val event = digestEvents(source, null, digest, on, now).single()
        for (disabled in listOf(on.copy(paused = true), on.copy(share = false), on.copy(enabled = false))) {
            assertTrue(digestEvents(source, null, digest, disabled, now).isEmpty())
        }
        val story = source.copy(config = ConversationConfig(rp = RpConfig(enabled = true)))
        assertTrue(digestEvents(story, null, digest, on, now).isEmpty())
        val seen = seenAfter(emptyList(), listOf(event), now)
        val recovered = digestEvents(source, null, digest, on, now + 1)
        assertEquals(event.id, recovered.single().id)
        assertTrue(mergePendingEvents(emptyList(), seen, recovered, now + 1).isEmpty())
    }

    @Test fun fullCompanionQueueEditsThenClockRollbackCannotResendConsumedItems() {
        val now = 1800000000000L
        val items = (0..EVENT_QUEUE_MAX).map { CompanionEvent("e$it", "s", "m$it", "h$it", now + it) }
        val end = now + EVENT_QUEUE_MAX
        val full = mergePendingEvents(emptyList(), emptyList(), items, end)
        assertEquals(items.drop(1), full)
        val edited = full.first().copy(id = "edited", hash = "changed", observed = end + 1)
        val queue = mergePendingEvents(full, emptyList(), listOf(edited, edited), end + 1)
        assertEquals(full.drop(1) + edited, queue)
        val receipts = seenAfter(emptyList(), queue, end + 1)
        val rolledBack = seenAfter(receipts, emptyList(), now - 3600000)
        assertTrue(mergePendingEvents(queue, rolledBack, queue, end + 2).isEmpty())
        assertEquals(listOf(edited), mergePendingEvents(queue, emptyList(), emptyList(), end + 1 + EVENT_TTL))
    }
}
