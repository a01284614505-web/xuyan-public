package me.rerere.rikkahub.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Register only exclusively created destinations, before writing the first byte. */
internal class ForkCopies {
    private val owned = mutableSetOf<String>()
    private var committed = false

    fun created(url: String) {
        check(!committed)
        owned += url
    }

    fun commit() {
        committed = true
    }

    fun abandoned(): Set<String> = if (committed) emptySet() else owned.toSet()
}

internal suspend fun <T> withForkCopies(
    cleanup: suspend (Set<String>) -> Unit,
    block: suspend (ForkCopies) -> T,
): T {
    val copies = ForkCopies()
    try {
        return block(copies)
    } finally {
        val abandoned = copies.abandoned()
        if (abandoned.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) { cleanup(abandoned) }
    }
}
