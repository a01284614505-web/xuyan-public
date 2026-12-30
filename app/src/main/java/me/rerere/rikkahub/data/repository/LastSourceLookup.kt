package me.rerere.rikkahub.data.repository

/** Single sequential scan only. Retain at most the last conversation, including a miss. */
internal fun <K : Any, V : Any> lastSourceLookup(load: suspend (K) -> V?): suspend (K) -> V? {
    var key: K? = null
    var value: V? = null
    return { next ->
        if (key != next) {
            val loaded = load(next)
            key = next
            value = loaded
        }
        value
    }
}
