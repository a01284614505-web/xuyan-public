package me.rerere.ai.provider

/** The prior provider measurement is never a token estimate for the unsent request. */
data class BudgetObservation(
    val sessionId: String,
    val modelId: String,
    val checkpointId: String?,
    val actualTokens: Long?,
    val limit: Long,
    val strict: Boolean,
    val modelWindow: Long?,
    val outputReserve: Long?,
    val source: BudgetPromptSource?,
) {
    val usableModelWindow: Long?
        get() = if (modelWindow != null && outputReserve != null)
            (modelWindow - outputReserve).takeIf { it > 0L } else null

    // Both thresholds are advisory: last usage includes input AND output, not the next input.
    val approachingModelWindow: Boolean
        get() = actualTokens?.let { count -> usableModelWindow?.let { count >= it - it / 10 } } == true

    val personalBudgetExceeded: Boolean
        get() = actualTokens?.let { limit > 0 && it > limit } == true
}

data class BudgetReminderUpdate(
    val clearPending: Boolean = false,
    val notice: BudgetObservation? = null,
)

/**
 * Process-local state shared across all interactive provider wrappers. Warnings are scoped to
 * the originating conversation/model/checkpoint and never grant permission. At most 256
 * conversations are retained; thrashing through more restarts the oldest warning state.
 */
class BudgetReminderTracker {
    private data class Scope(
        val modelId: String, val checkpointId: String?, val limit: Long, val strict: Boolean,
        val modelWindow: Long?, val outputReserve: Long?,
    )
    private data class Entry(
        val scope: Scope, val lastNotified: Long? = null, val personal: Boolean = false, val nearWindow: Boolean = false,
    )
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    @Synchronized
    fun observe(value: BudgetObservation): BudgetReminderUpdate {
        val scope = Scope(value.modelId, value.checkpointId, value.limit, value.strict, value.modelWindow, value.outputReserve)
        val existing = entries[value.sessionId]
        val sameScope = existing?.scope == scope
        var entry = if (sameScope) existing!! else Entry(scope)
        val clearOld = existing != null && !sameScope
        val actual = value.actualTokens
        // Unknown is not a fresh measured drop; only a changed model/checkpoint/setting resets it.
        if (actual == null || actual < 0L) {
            put(value.sessionId, entry)
            return BudgetReminderUpdate(clearPending = clearOld || value.limit <= 0L)
        }
        // A strict over-budget request is handled by its independent approval queue.
        val personal = value.personalBudgetExceeded && !value.strict
        val near = value.limit > 0L && value.approachingModelWindow && !(value.strict && value.personalBudgetExceeded)
        if (!personal && !near) {
            put(value.sessionId, Entry(scope))
            return BudgetReminderUpdate(clearPending = true)
        }
        val last = entry.lastNotified
        val grew = last != null && actual > last && actual - last > maxOf(4096L, last / 4)
        if (last == null || grew || (personal && !entry.personal) || (near && !entry.nearWindow)) {
            entry = Entry(scope, actual, personal, near)
            put(value.sessionId, entry)
            return BudgetReminderUpdate(clearPending = clearOld, notice = value)
        }
        // A genuine drop below one boundary re-arms that boundary independently.
        if (entry.personal != personal || entry.nearWindow != near) {
            entry = entry.copy(personal = personal, nearWindow = near)
        }
        put(value.sessionId, entry)
        return BudgetReminderUpdate(clearPending = clearOld)
    }

    private fun put(session: String, entry: Entry) {
        entries[session] = entry
        if (entries.size > 256) entries.remove(entries.keys.first())
    }
}
