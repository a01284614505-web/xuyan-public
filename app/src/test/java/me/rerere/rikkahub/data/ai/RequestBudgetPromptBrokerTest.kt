package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.rerere.ai.provider.RequestBudgetDecision
import me.rerere.ai.provider.RequestBudgetPrompt
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RequestBudgetPromptBrokerTest {
    private fun prompt(id: String) = RequestBudgetPrompt(id, 50000, 32000, true, true, true)

    @Test
    fun `only visible conversation and fresh request can be approved`() = runTest {
        val broker = RequestBudgetPromptBroker()
        assertEquals(RequestBudgetDecision.CANCEL, broker.request(prompt("a")))
        broker.openConversation("a")
        val first = async { broker.request(prompt("a")) }
        runCurrent()
        val old = broker.pending.value.getValue("a")
        assertFalse(broker.answer("b", old.id, RequestBudgetDecision.SEND_ONCE))
        assertFalse(broker.answer("a", Uuid.random(), RequestBudgetDecision.SEND_ONCE))
        assertTrue(broker.answer("a", old.id, RequestBudgetDecision.SEND_ONCE))
        assertEquals(RequestBudgetDecision.SEND_ONCE, first.await())
        val second = async { broker.request(prompt("a")) }
        runCurrent()
        assertFalse(broker.answer("a", old.id, RequestBudgetDecision.SEND_ONCE))
        broker.closeConversation("a")
        assertEquals(RequestBudgetDecision.CANCEL, second.await())
        assertTrue(broker.pending.value.isEmpty())
    }

    @Test
    fun `cancelled waiter removed without leaking to next request`() = runTest {
        val broker = RequestBudgetPromptBroker()
        broker.openConversation("a")
        val first = async { broker.request(prompt("a")) }
        runCurrent()
        first.cancel()
        runCurrent()
        assertTrue(broker.pending.value.isEmpty())
        val second = async { broker.request(prompt("a")) }
        runCurrent()
        val current = broker.pending.value.getValue("a")
        assertTrue(broker.answer("a", current.id, RequestBudgetDecision.REMOVE_TOOLS))
        assertEquals(RequestBudgetDecision.REMOVE_TOOLS, second.await())
    }
}
