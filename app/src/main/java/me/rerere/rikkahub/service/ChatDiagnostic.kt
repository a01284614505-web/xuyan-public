package me.rerere.rikkahub.service

/** Only use fixed operation names. Throwable messages can contain prompts, URLs and keys. */
internal fun chatDiagnostic(operation: String, failure: Throwable): String =
    "$operation (${failure.javaClass.simpleName.ifBlank { "Throwable" }})"
