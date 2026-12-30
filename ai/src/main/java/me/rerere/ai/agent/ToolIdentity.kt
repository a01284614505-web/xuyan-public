package me.rerere.ai.agent

internal fun checkToolIdentities(all: List<String>, pending: List<String>) {
    val counts = all.groupingBy { it }.eachCount()
    check(pending.all { it.isNotBlank() && counts[it] == 1 }) {
        "Missing or duplicate tool call ID. No tools in this batch were executed."
    }
}

// Tool outputs become model input. Never include stack frames or nested exceptions.
internal fun toolFailureSummary(error: Throwable): String =
    "[${error.javaClass.name}] ${error.message.orEmpty().take(512)}"
