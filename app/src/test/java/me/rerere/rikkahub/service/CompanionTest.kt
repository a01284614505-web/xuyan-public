package me.rerere.rikkahub.service

import kotlinx.coroutines.test.runTest
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.service.companion.canShareDigest
import me.rerere.rikkahub.service.companion.CompanionOptions
import me.rerere.rikkahub.service.companion.Decision
import me.rerere.rikkahub.service.companion.bubbles
import me.rerere.rikkahub.service.companion.allowedInstruction
import me.rerere.rikkahub.service.companion.collapseBubbleEnvelope
import me.rerere.rikkahub.service.companion.withoutBubbleEnvelope
import me.rerere.rikkahub.service.companion.revise
import me.rerere.rikkahub.service.companion.sequenceParts
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class CompanionTest {
    @Test
    fun disabledOrRpDeliveryNeverInjectsBubbleProtocol() {
        val disabled = me.rerere.rikkahub.data.model.MessageDeliveryOptions()
        val regular = disabled.copy(continuous = true)
        val instruction = regular.instruction()
        assertEquals("", disabled.allowedInstruction(instruction, rp = false))
        assertEquals("", regular.allowedInstruction(instruction, rp = true))
        assertEquals(instruction, regular.allowedInstruction(instruction, rp = false))
        assertTrue(instruction.contains("通常只回一条"))
        assertEquals(instruction, regular.copy(rpContinuous = true).allowedInstruction(instruction, rp = true))
        val realtime = "【续演实时对话】继续或等待"
        assertEquals("", regular.allowedInstruction(realtime, rp = false))
        assertEquals(realtime, disabled.copy(realtime = true).allowedInstruction(realtime, rp = false))
        assertEquals("", disabled.copy(realtime = true).allowedInstruction(realtime, rp = true))
        assertEquals(realtime, disabled.copy(realtime = true, rpContinuous = true).allowedInstruction(realtime, rp = true))
    }

    @Test
    fun disabledModeKeepsCompleteLegacyWritingAndUserAuthoredLiteralText() {
        val chapter1 = "甲 " + "正文".repeat(10000)
        val chapter2 = "乙 " + "后文".repeat(10000)
        val unfinished = "丙 未闭合的尾段"
        val raw = "<bubble>$chapter1</bubble><bubble>$chapter2</bubble><bubble>$unfinished"
        val cleaned = collapseBubbleEnvelope(raw)
        assertEquals(listOf(chapter1, chapter2, unfinished).joinToString("\n\n"), cleaned)
        val assistant = UIMessage.assistant(raw)
        val outbound = assistant.withoutBubbleEnvelope()
        assertEquals(cleaned, outbound.toText())
        assertEquals(raw, assistant.toText()) // stored message remains untouched
        assertEquals(assistant.id, outbound.id)
        val literal = "在 XML 中 <bubble> 是一个标签。"
        assertEquals(literal, collapseBubbleEnvelope(literal))
        assertEquals("```xml\n<bubble>a</bubble>\n```", collapseBubbleEnvelope("```xml\n<bubble>a</bubble>\n```"))
        val user = UIMessage.user(raw)
        assertSame(user, user.withoutBubbleEnvelope())
    }

    @Test
    fun modelBoundariesAndPartialResponse() {
        val plain = "一。二？三！"
        assertEquals(listOf(plain), bubbles(plain, 5))
        val raw = "<bubble>一</bubble><bubble>二</bubble><bubble>三"
        assertEquals(listOf("一"), bubbles(raw, 5, streaming = true))
        assertEquals(listOf("一", "二", "三"), bubbles(raw, 5))
        assertEquals(listOf("一", "二\n\n三"), bubbles(raw, 2))
        assertEquals(listOf("one", "two"), bubbles("""{"messages":["one","two""", 5))
    }

    @Test
    fun jsonMetadataAndIncompleteStreamAreNotSeparateBubbles() {
        val structured = """{"messages":["one","two"],"reason":"not a message"}"""
        assertEquals(listOf("one", "two"), bubbles(structured, 5))
        assertEquals(listOf("one"), bubbles(structured, 5, streaming = true))
        assertEquals(listOf("one\n\ntwo"), bubbles(structured, 0))
        val interrupted = "<bubble>可见</bubble><bubble>尚未发送"
        val message = UIMessage.assistant(interrupted)
        val (preview, pending) = message.sequenceParts(5, streaming = true)
        assertEquals("可见", preview.toText())
        assertTrue(pending.isEmpty())
        assertEquals(listOf("尚未发送"), message.sequenceParts(5, streaming = false).second)
    }

    @Test
    fun sharedDigestRequiresLiveOwnersAndMutualMemoryPermission() {
        val target = Assistant(enableMemory = true, useGlobalMemory = true, enableRecentChatsReference = true)
        val source = Assistant(enableMemory = true, useGlobalMemory = true, enableRecentChatsReference = true)
        val a = Conversation.ofId(Uuid.random(), assistantId = target.id)
        val b = Conversation.ofId(Uuid.random(), assistantId = source.id)
        assertTrue(canShareDigest(a, target, b, source))
        assertFalse(canShareDigest(a, target.copy(enableRecentChatsReference = false), b, source))
        assertFalse(canShareDigest(a, target, b, source.copy(enableMemory = false)))
        assertFalse(canShareDigest(a, target, b, source.copy(useGlobalMemory = false)))
        assertFalse(canShareDigest(a, target, b, target)) // source assistant was removed and lookup fell back
        assertFalse(canShareDigest(a, target, b.copy(config = ConversationConfig(wasStory = true)), source))
        assertFalse(canShareDigest(a.copy(config = ConversationConfig(wasStory = true)), target, b, source))
        val sameAssistant = target.copy(useGlobalMemory = false)
        assertTrue(canShareDigest(a, sameAssistant, b.copy(assistantId = target.id), sameAssistant))
    }

    @Test
    fun silenceAndDirectionAreEnforcedLocally() {
        val o = CompanionOptions(enabled = true, explore = false, start = 0, end = 0)
        val plan = Decision(true, "unfinished", "here", "follow", "design")
        assertTrue(plan.allowed(o, "here"))
        assertFalse(plan.allowed(o, "elsewhere"))
        assertFalse(plan.copy(speak = false).allowed(o, "here"))
        assertFalse(plan.copy(direction = "new").allowed(o, "here"))
        assertTrue(plan.copy(generate = false, recall = true).allowed(o, "here"))
        val now = 1800000000000L
        assertEquals(now + 86400000L, o.copy(limit = 1).due(now, 0, 0, listOf(now)))
    }

    @Test
    fun editsInvalidateEvidenceAndConflictingQuotesRetainTheirOrigins() {
        val node = Uuid.random()
        val msg = UIMessage.user("我喜欢红色")
        val c = Conversation.ofId(Uuid.random()).upsertMessage(node, msg)
        val first = revise(c, null, 1)
        assertSame(first, revise(c, first, 2))
        val next = c.upsertMessage(Uuid.random(), UIMessage.user("我喜欢蓝色"))
        val second = revise(next, first, 3)
        assertEquals(2, second.entries.map { it.message }.distinct().size)
        assertEquals(msg.id.toString(), second.entries.first().message)
        val edited = next.upsertMessage(node, msg.copy(parts = listOf(UIMessagePart.Text("喜欢绿色"))))
        assertFalse(revise(edited, second, 4).excerpt().contains("红色"))
    }

    @Test
    fun deliveryUsesLiveSessionAndRejectsReplaysAndInterruptions() = runTest {
        val c = Conversation.ofId(Uuid.random()).upsertMessage(Uuid.random(), UIMessage.user("hello"))
        val store = FakeConversationStore(c)
        val session = ConversationSession(c.id, c, this, store, {})
        session.initialize(load = { c })
        val first = UIMessage.assistant("one").copy(proactive = true)
        assertNull(session.appendCompanion(c, first) { false })
        val saved = checkNotNull(session.appendCompanion(c, first) { true })
        assertNull(session.appendCompanion(c, first) { true })
        session.inbox.enqueue(listOf(UIMessagePart.Text("stop")))
        assertNull(session.appendCompanion(saved, UIMessage.assistant("two")) { true })
        assertEquals(1, store.writes.size)
        assertEquals(first, store.persisted?.currentMessages?.last())
    }

    @Test
    fun nextBubbleUsesTheSavedSnapshotAndExternalEditCancelsRemainingMessages() = runTest {
        val c = Conversation.ofId(Uuid.random()).upsertMessage(Uuid.random(), UIMessage.user("hello"))
        val store = FakeConversationStore(c)
        val session = ConversationSession(c.id, c, this, store, {})
        session.initialize(load = { c })
        val first = checkNotNull(session.appendCompanion(c, UIMessage.assistant("one")) { true })
        val second = checkNotNull(session.appendCompanion(first, UIMessage.assistant("two")) { true })
        session.update { it.copy(title = "edited during sequence") }
        assertNull(session.appendCompanion(second, UIMessage.assistant("stale")) { true })
        assertEquals(listOf("hello", "one", "two"), store.persisted?.currentMessages?.map { it.toText() })
    }
}
