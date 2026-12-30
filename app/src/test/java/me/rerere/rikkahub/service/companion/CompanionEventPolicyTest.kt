package me.rerere.rikkahub.service.companion

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class CompanionEventPolicyTest {
    @Test fun delayedNotificationRechecksLocalWindowAndClock() {
        val before = java.time.Instant.parse("2026-01-10T21:59:59Z").toEpochMilli()
        val utc = java.time.ZoneId.of("UTC")
        val config = CompanionOptions(enabled = true, start = 22, end = 8)
        assertTrue(config.windowOpen(before, before, utc))
        assertFalse(config.windowOpen(before, before + 1000, utc))
        assertFalse(config.windowOpen(before, before, java.time.ZoneId.of("Asia/Shanghai")))
        assertFalse(config.windowOpen(before, before - 1, utc))
        assertFalse(config.copy(paused = true).windowOpen(before, before, utc))
        assertTrue(config.windowOpen(before, before + 1000 + 10 * 3_600_000L, utc))
    }

    private fun opts(target: Conversation, now: Long) = CompanionOptions(
        enabled = true, eventDriven = true, share = true,
        dedicatedConversationId = target.id.toString(), dedicatedAssistantId = target.assistantId.toString(),
        eventModeSince = now - 60_000, start = 0, end = 0, idle = 5, eventCooldownMinutes = 15,
    )

    @Test fun freshUserEvidenceIsAnEventButOwnProactiveMessageIsNot() {
        val now = System.currentTimeMillis()
        val target = Conversation.ofId(Uuid.random())
        val source = Conversation.ofId(Uuid.random())
        val config = opts(target, now)
        val before = revise(source, null, now)
        val withUser = source.upsertMessage(Uuid.random(), UIMessage.user("项目已经完成了，今天提交了"))
        val after = revise(withUser, before, now)
        val events = digestEvents(withUser, before, after, config, now + 1000)
        assertEquals(1, events.size)
        assertEquals(withUser.id.toString(), events.single().source)
        assertFalse(events.single().id.contains("项目"))
        assertTrue(digestEvents(withUser, after, after, config, now + 1000).isEmpty())
        val ownAssistant = withUser.upsertMessage(Uuid.random(), UIMessage.assistant("已完成另一件工作").copy(proactive = true))
        assertTrue(digestEvents(ownAssistant, after, revise(ownAssistant, after, now + 1000), config, now + 1000).isEmpty())
        val dedicated = target.upsertMessage(Uuid.random(), UIMessage.user("决定测试"))
        assertTrue(digestEvents(dedicated, null, revise(dedicated, null, now + 1000), config, now + 1000).isEmpty())
    }

    @Test fun noEventsBeforeBindingWithoutConsentOrFromRp() {
        val now = System.currentTimeMillis() + 1000
        val target = Conversation.ofId(Uuid.random())
        val source = Conversation.ofId(Uuid.random()).upsertMessage(Uuid.random(), UIMessage.user("今天打算测试"))
        val config = opts(target, now)
        val d = revise(source, null, now)
        assertTrue(digestEvents(source, null, d, config.copy(eventModeSince = now + 10), now).isEmpty())
        assertTrue(digestEvents(source, null, d, config.copy(share = false), now).isEmpty())
        assertTrue(digestEvents(source.copy(config = ConversationConfig(wasStory = true)), null, d, config, now).isEmpty())
        assertTrue(config.matchesDedicated(target))
        assertFalse(config.matchesDedicated(target.copy(config = ConversationConfig(wasStory = true))))
        assertFalse(config.matchesDedicated(source))
        assertFalse(config.matchesDedicated(target.copy(assistantId = Uuid.random())))
    }

    @Test fun eventsDeduplicateMergeEditsAndNeverResendConsumedVersion() {
        val now = 1800000000000L
        val e = CompanionEvent("e", "s", "m", "h", now)
        val newer = e.copy(id = "e2", hash = "h2", observed = now + 1)
        assertEquals(listOf(e), mergePendingEvents(listOf(e), emptyList(), listOf(e), now))
        assertEquals(listOf(newer), mergePendingEvents(listOf(e), emptyList(), listOf(newer), now + 1))
        val seen = seenAfter(emptyList(), listOf(newer), now + 1)
        assertTrue(mergePendingEvents(emptyList(), seen, listOf(newer), now + 2).isEmpty())
        assertTrue(mergePendingEvents(listOf(e), emptyList(), emptyList(), now + EVENT_TTL + 1).isEmpty())
    }

    @Test fun recoveredDigestCannotReplayAfterClockRollbackAndAnotherDelivery() {
        val now = 1800000000000L
        val original = CompanionEvent("old", "source", "message", "hash", now)
        val receipts = seenAfter(emptyList(), listOf(original), now)
        val earlier = now - 60000
        val recovered = original.copy(observed = earlier)
        val fresh = CompanionEvent("fresh", "source", "other", "new", earlier)
        val pending = mergePendingEvents(emptyList(), receipts, listOf(recovered, fresh), earlier)
        assertEquals(listOf(fresh), pending)
        val restarted = seenAfter(receipts, pending, earlier)
        assertTrue(mergePendingEvents(emptyList(), restarted, listOf(original, fresh), now).isEmpty())
        assertTrue(seenAfter(restarted, emptyList(), now + EVENT_TTL + 1).isEmpty())
    }

    @Test fun eventCooldownDoesNotUseLegacyDailyContactLimit() {
        val now = 1800000000000L
        val config = opts(Conversation.ofId(Uuid.random()), now).copy(limit = 1)
        assertEquals(now + 15 * 60000L, config.eventDue(now, now, now - 600000L))
        assertEquals(now + 86400000L, config.due(now, 0, 0, listOf(now)))
        assertEquals(now + 5 * 60000L, config.copy(eventCooldownMinutes = 0).eventDue(now, now, now - 600000L))
    }

    @Test fun modelSilenceAndInvalidPlanAreNotTheSame() {
        val target = Conversation.ofId(Uuid.random())
        val config = opts(target, System.currentTimeMillis())
        val id = target.id.toString()
        val silent = parsePlannerDecision("""{"speak":false,"reason":"已经回答"}""", id)
        assertFalse(silent.speak)
        val valid = parsePlannerDecision("""{"speak":true,"reason":"新进展","direction":"FOLLOW","topic":"更新"}""", id)
        assertTrue(valid.allowed(config, id))
        assertEquals(id, valid.target)
        assertEquals("投递目标不匹配", valid.copy(target = "wrong").rejection(config, id))
        assertEquals("跟进方向未授权", valid.rejection(config.copy(follow = false), id))
        assertEquals("未知话题方向", valid.copy(direction = "???").rejection(config, id))
        assertThrows(PlannerParseException::class.java) { parsePlannerDecision("garbage", id) }
        assertThrows(PlannerParseException::class.java) { parsePlannerDecision("""{"speak":true}""", id) }
    }
    @Test fun dedicatedZeroIdleDoesNotWaitForOrCancelOnOtherConversations() {
        val now = 1800000000000L
        val target = Conversation.ofId(Uuid.random())
        val config = opts(target, now).copy(eventIdleMinutes = 0)
        assertEquals(now, config.eventDue(now, 0, now, 0))
        assertFalse(config.cancelsForInput(Uuid.random().toString()))
        assertTrue(config.cancelsForInput(target.id.toString()))
        assertTrue(config.eventActivityStillValid(now - 1000, now, 0, 0))
        assertFalse(config.eventActivityStillValid(now - 1000, now, 0, now))
        assertEquals(now + 30_000, config.eventDue(now, 0, now, now))
        val idle = config.copy(eventIdleMinutes = 10)
        assertTrue(idle.cancelsForInput(Uuid.random().toString()))
        assertEquals(now + 10 * 60000L, idle.eventDue(now, 0, now))
    }
}
