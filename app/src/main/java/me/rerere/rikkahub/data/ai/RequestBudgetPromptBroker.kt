package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.ai.provider.RequestBudgetDecision
import me.rerere.ai.provider.RequestBudgetPrompt
import kotlin.uuid.Uuid

/** Scoped to a visible chat, not a global approval or permission. Never stores request contents. */
class RequestBudgetPromptBroker {
    data class Pending(val id: Uuid, val prompt: RequestBudgetPrompt)
    private data class Waiter(val item: Pending, val answer: CompletableDeferred<RequestBudgetDecision>)
    private val lock = Any()
    private val visible = mutableMapOf<String, Int>()
    private val waiters = mutableMapOf<String, Waiter>()
    private val _pending = MutableStateFlow<Map<String, Pending>>(emptyMap())
    val pending = _pending.asStateFlow()

    fun openConversation(id: String) = synchronized(lock) {
        visible[id] = (visible[id] ?: 0) + 1
    }

    fun closeConversation(id: String) = synchronized(lock) {
        val count = visible[id] ?: return@synchronized
        if (count > 1) visible[id] = count - 1 else {
            visible.remove(id)
            waiters.remove(id)?.answer?.complete(RequestBudgetDecision.CANCEL)
            publish()
        }
    }

    suspend fun request(prompt: RequestBudgetPrompt): RequestBudgetDecision {
        val waiter = synchronized(lock) {
            if (visible[prompt.sessionId] == null || waiters.containsKey(prompt.sessionId)) return RequestBudgetDecision.CANCEL
            Waiter(Pending(Uuid.random(), prompt), CompletableDeferred()).also {
                waiters[prompt.sessionId] = it
                publish()
            }
        }
        return try { waiter.answer.await() } finally {
            synchronized(lock) {
                if (waiters[prompt.sessionId] === waiter) {
                    waiters.remove(prompt.sessionId)
                    publish()
                }
            }
        }
    }

    /** A stale button from a prior attempt or another page cannot approve a request. */
    fun answer(conversationId: String, requestId: Uuid, decision: RequestBudgetDecision): Boolean =
        synchronized(lock) {
            val waiter = waiters[conversationId] ?: return@synchronized false
            if (waiter.item.id != requestId || visible[conversationId] == null) return@synchronized false
            if (decision == RequestBudgetDecision.SEND_ONCE && !waiter.item.prompt.canSendOnce) return@synchronized false
            if (decision == RequestBudgetDecision.REMOVE_SEARCH && !waiter.item.prompt.canRemoveSearch) return@synchronized false
            if (decision == RequestBudgetDecision.REMOVE_TOOLS && !waiter.item.prompt.canRemoveTools) return@synchronized false
            waiters.remove(conversationId)
            publish()
            waiter.answer.complete(decision)
        }

    private fun publish() { _pending.value = waiters.mapValues { it.value.item } }
}
