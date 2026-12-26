package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.ai.provider.BudgetObservation
import me.rerere.ai.provider.BudgetReminderTracker
import me.rerere.ai.provider.RequestBudgetDecision
import me.rerere.ai.provider.RequestBudgetPrompt
import kotlin.uuid.Uuid

/**
 * Process-local FIFO queue of explicitly interactive budget requests. The root foreground
 * Activity is the only UI allowed to answer. Hidden conversations do not cancel a waiter;
 * cancellation of the owning generation (including stop/delete) removes it in finally.
 * Nothing here authorizes another conversation or stores a request body.
 */
class RequestBudgetPromptBroker {
    data class Pending(val id: Uuid, val prompt: RequestBudgetPrompt)
    data class Notice(val id: Uuid, val observation: BudgetObservation)
    data class Presentation(
        val host: Uuid? = null,
        val queue: List<Pending> = emptyList(),
        val notices: List<Notice> = emptyList(),
    )
    private data class Waiter(val item: Pending, val answer: CompletableDeferred<RequestBudgetDecision>)
    private val lock = Any()
    private val resumedHosts = linkedSetOf<Uuid>()
    private val waiters = linkedMapOf<String, Waiter>()
    private val reminders = BudgetReminderTracker()
    private val notices = linkedMapOf<String, Notice>()
    private val _presentation = MutableStateFlow(Presentation())
    val presentation = _presentation.asStateFlow()

    fun resumeHost(host: Uuid) = synchronized(lock) {
        resumedHosts.remove(host)
        resumedHosts.add(host)
        publish()
    }

    fun pauseHost(host: Uuid) = synchronized(lock) {
        resumedHosts.remove(host)
        publish()
    }

    /** Advisory notification only: never delays a request or grants budget approval. */
    fun observe(observation: BudgetObservation) = synchronized(lock) {
        val update = reminders.observe(observation)
        var changed = false
        if (update.clearPending) changed = notices.remove(observation.sessionId) != null
        update.notice?.let { notice ->
            notices[notice.sessionId] = Notice(Uuid.random(), notice)
            while (notices.size > 12) notices.remove(notices.keys.first())
            changed = true
        }
        if (changed) publish()
    }

    fun dismissNotice(host: Uuid, id: Uuid) = synchronized(lock) {
        if (resumedHosts.lastOrNull() != host) return@synchronized
        val match = notices.entries.firstOrNull { it.value.id == id } ?: return@synchronized
        notices.remove(match.key)
        publish()
    }

    suspend fun request(prompt: RequestBudgetPrompt): RequestBudgetDecision {
        val waiter = synchronized(lock) {
            // Two concurrent prompts for the same session cannot both be safely answered.
            if (waiters.containsKey(prompt.sessionId)) return RequestBudgetDecision.CANCEL
            Waiter(Pending(Uuid.random(), prompt), CompletableDeferred()).also {
                waiters[prompt.sessionId] = it
                publish()
            }
        }
        return try {
            if (prompt.timeoutSeconds > 0) withTimeoutOrNull(prompt.timeoutSeconds.coerceIn(1, 3600) * 1000L) {
                waiter.answer.await()
            } ?: RequestBudgetDecision.CANCEL else waiter.answer.await()
        } finally {
            synchronized(lock) {
                if (waiters[prompt.sessionId] === waiter) {
                    waiters.remove(prompt.sessionId)
                    publish()
                }
            }
        }
    }

    /** Only the resumed root host may answer the current FIFO item, exactly once. */
    fun answer(host: Uuid, conversationId: String, requestId: Uuid, decision: RequestBudgetDecision): Boolean =
        synchronized(lock) {
            if (resumedHosts.lastOrNull() != host) return@synchronized false
            val waiter = waiters[conversationId] ?: return@synchronized false
            if (waiters.values.firstOrNull() !== waiter || waiter.item.id != requestId) return@synchronized false
            if (decision == RequestBudgetDecision.SEND_ONCE && !waiter.item.prompt.canSendOnce) return@synchronized false
            if (decision == RequestBudgetDecision.SEND_TURN && !waiter.item.prompt.canSendTurn) return@synchronized false
            if (decision == RequestBudgetDecision.REMOVE_SEARCH && !waiter.item.prompt.canRemoveSearch) return@synchronized false
            if (decision == RequestBudgetDecision.REMOVE_TOOLS && !waiter.item.prompt.canRemoveTools) return@synchronized false
            waiters.remove(conversationId)
            publish()
            waiter.answer.complete(decision)
        }

    private fun publish() {
        _presentation.value = Presentation(resumedHosts.lastOrNull(), waiters.values.map { it.item }, notices.values.toList())
    }
}
