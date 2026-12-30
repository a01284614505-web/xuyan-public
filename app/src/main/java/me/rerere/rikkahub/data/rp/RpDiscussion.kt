package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Main-thread confined, owned by one modal. Never a conversation, checkpoint or tool result. */
internal class RpDiscussion {
    class Request(val prefix: List<Pair<String, String>>, val question: String)

    var turns = emptyList<Pair<String, String>>()
        private set
    private var pending: Request? = null
    private var closed = false

    // null means regenerate the last exchange. Retain the old answer until success.
    suspend fun ask(question: String?, provider: suspend (Request) -> String): Boolean {
        if (closed || pending != null) return false
        val text = question ?: turns.lastOrNull()?.first ?: return false
        if (text.isBlank()) return false
        val request = Request(if (question == null) turns.dropLast(1) else turns, text)
        pending = request
        try {
            val answer = provider(request)
            currentCoroutineContext().ensureActive()
            if (pending !== request) return false
            check(answer.isNotBlank()) { "模型没有返回文本" }
            turns = request.prefix + (text to answer)
            return true
        } finally {
            if (pending === request) pending = null
        }
    }

    fun cancel() { pending = null }

    fun close() {
        closed = true
        cancel()
        turns = emptyList()
    }

    fun takeSelection(turn: Pair<String, String>, start: Int, end: Int): String? {
        if (closed || pending != null || turns.none { it === turn }) return null
        if (start < 0 || start >= end || end > turn.second.length) return null
        val selected = turn.second.substring(start, end).takeIf { it.isNotBlank() } ?: return null
        close()
        return selected
    }
}
