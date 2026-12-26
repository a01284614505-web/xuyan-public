package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import me.rerere.ai.provider.BudgetPromptSource
import me.rerere.ai.provider.BudgetObservation
import me.rerere.ai.provider.RequestBudgetDecision
import me.rerere.ai.provider.RequestBudgetPrompt
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RequestBudgetPromptBrokerTest {
    private fun prompt(id: String) = RequestBudgetPrompt(id, 50000, 32000, true, true, true,
        source = BudgetPromptSource("chat $id", "assistant $id", "model $id"))

    @Test fun `global FIFO can answer another chat but not skip head or cross authorize`() = runTest {
        val broker = RequestBudgetPromptBroker()
        val host = Uuid.random()
        broker.resumeHost(host)
        val a = async { broker.request(prompt("a")) }
        val b = async { broker.request(prompt("b")) }
        val c = async { broker.request(prompt("c")) }
        runCurrent()
        val queue = broker.presentation.value.queue
        assertEquals(listOf("a", "b", "c"), queue.map { it.prompt.sessionId })
        assertEquals("assistant b", queue[1].prompt.source?.assistantName)
        assertFalse(broker.answer(host, "b", queue[1].id, RequestBudgetDecision.SEND_ONCE))
        assertFalse(broker.answer(host, "b", queue[0].id, RequestBudgetDecision.SEND_ONCE))
        assertFalse(broker.answer(host, "a", Uuid.random(), RequestBudgetDecision.SEND_ONCE))
        assertTrue(broker.answer(host, "a", queue[0].id, RequestBudgetDecision.SEND_ONCE))
        assertEquals(RequestBudgetDecision.SEND_ONCE, a.await())
        assertFalse(b.isCompleted)
        assertFalse(broker.answer(host, "a", queue[0].id, RequestBudgetDecision.SEND_ONCE))
        assertTrue(broker.answer(host, "b", queue[1].id, RequestBudgetDecision.REMOVE_TOOLS))
        assertEquals(RequestBudgetDecision.REMOVE_TOOLS, b.await())
        assertTrue(broker.answer(host, "c", queue[2].id, RequestBudgetDecision.CANCEL))
        assertEquals(RequestBudgetDecision.CANCEL, c.await())
        assertTrue(broker.presentation.value.queue.isEmpty())
    }

    @Test fun `background queue waits and only current resumed host can decide`() = runTest {
        val broker = RequestBudgetPromptBroker()
        val host = Uuid.random()
        val second = Uuid.random()
        val answer = async { broker.request(prompt("a").copy(canSendTurn = true)) }
        runCurrent()
        val pending = broker.presentation.value.queue.single()
        assertNull(broker.presentation.value.host)
        assertFalse(broker.answer(host, "a", pending.id, RequestBudgetDecision.SEND_TURN))
        broker.resumeHost(host)
        broker.pauseHost(host)
        advanceTimeBy(600000)
        assertFalse(answer.isCompleted)
        assertNull(broker.presentation.value.host)
        assertFalse(broker.answer(host, "a", pending.id, RequestBudgetDecision.SEND_TURN))
        broker.resumeHost(host)
        broker.resumeHost(second)
        assertFalse(broker.answer(host, "a", pending.id, RequestBudgetDecision.SEND_TURN))
        assertEquals(second, broker.presentation.value.host)
        assertTrue(broker.answer(second, "a", pending.id, RequestBudgetDecision.SEND_TURN))
        assertEquals(RequestBudgetDecision.SEND_TURN, answer.await())
        broker.pauseHost(second)
        assertEquals(host, broker.presentation.value.host)
    }

    @Test fun `timeout behind head and no timeout are independent`() = runTest {
        val broker = RequestBudgetPromptBroker()
        val host = Uuid.random()
        val first = async { broker.request(prompt("a")) }
        val timed = async { broker.request(prompt("b").copy(timeoutSeconds = 2)) }
        val third = async { broker.request(prompt("c")) }
        runCurrent()
        val old = broker.presentation.value.queue[1]
        advanceTimeBy(2001)
        assertEquals(RequestBudgetDecision.CANCEL, timed.await())
        assertEquals(listOf("a", "c"), broker.presentation.value.queue.map { it.prompt.sessionId })
        assertFalse(first.isCompleted || third.isCompleted)
        broker.resumeHost(host)
        assertFalse(broker.answer(host, "b", old.id, RequestBudgetDecision.SEND_ONCE))
        assertTrue(broker.answer(host, "a", broker.presentation.value.queue.first().id, RequestBudgetDecision.CANCEL))
        assertTrue(broker.answer(host, "c", broker.presentation.value.queue.first().id, RequestBudgetDecision.SEND_ONCE))
        assertEquals(RequestBudgetDecision.CANCEL, first.await())
        assertEquals(RequestBudgetDecision.SEND_ONCE, third.await())
    }

    @Test fun `stop delete cancellation clears only its own pending item`() = runTest {
        val broker = RequestBudgetPromptBroker()
        val host = Uuid.random()
        broker.resumeHost(host)
        val first = async { broker.request(prompt("a")) }
        val second = async { broker.request(prompt("b").copy(canRemoveTools = false, canRemoveSearch = false)) }
        runCurrent()
        val old = broker.presentation.value.queue.first()
        assertEquals(RequestBudgetDecision.CANCEL, broker.request(prompt("a")))
        first.cancel()
        runCurrent()
        val next = broker.presentation.value.queue.single()
        assertEquals("b", next.prompt.sessionId)
        assertFalse(broker.answer(host, "a", old.id, RequestBudgetDecision.SEND_ONCE))
        assertFalse(broker.answer(host, "b", next.id, RequestBudgetDecision.REMOVE_TOOLS))
        assertFalse(broker.answer(host, "b", next.id, RequestBudgetDecision.REMOVE_SEARCH))
        assertFalse(broker.answer(host, "b", next.id, RequestBudgetDecision.SEND_TURN))
        assertTrue(broker.answer(host, "b", next.id, RequestBudgetDecision.CANCEL))
        assertEquals(RequestBudgetDecision.CANCEL, second.await())
    }
    @Test fun `nonblocking notices isolate chats and do not enter approval FIFO`() = runTest {
        val broker = RequestBudgetPromptBroker()
        val host = Uuid.random()
        broker.resumeHost(host)
        fun observation(id: String, tokens: Long?) = BudgetObservation(id, "m", null, tokens,
            96000L, false, 128000L, 8000L, BudgetPromptSource(id, "assistant", "model"))
        broker.observe(observation("a", 98000L))
        broker.observe(observation("a", 101000L))
        broker.observe(observation("b", 98000L))
        assertTrue(broker.presentation.value.queue.isEmpty())
        assertEquals(listOf("a", "b"), broker.presentation.value.notices.map { it.observation.sessionId })
        val first = broker.presentation.value.notices.first()
        broker.dismissNotice(Uuid.random(), first.id)
        assertEquals(2, broker.presentation.value.notices.size)
        broker.dismissNotice(host, first.id)
        broker.observe(observation("a", 102000L))
        assertEquals(listOf("b"), broker.presentation.value.notices.map { it.observation.sessionId })
        broker.observe(observation("a", 30000L))
        broker.observe(observation("a", 98000L))
        assertEquals(listOf("b", "a"), broker.presentation.value.notices.map { it.observation.sessionId })
    }

}
