package me.rerere.rikkahub.data.rp

internal sealed interface StAction {
    data class Send(val line: String, val asCharacter: Boolean = false) : StAction
    data class Draft(val line: String) : StAction
    data object Trigger : StAction
}

private val sendAs = Regex("""^/sendas\s+name=(?:"([^"\r\n|]{1,64})"|([^\s|]{1,64}))(?:\s+compact=true)?\s+(.+)$""")

/** A deliberately small text protocol. No command evaluation, pipes or host callbacks. */
internal fun parseStAction(raw: String): StAction? {
    if (raw.length !in 1..4096 || '|' in raw || '\u0000' in raw) return null
    val command = raw.trim().replace(Regex("[\\r\\n]+"), " ")
    if (command == "/trigger") return StAction.Trigger
    val match = sendAs.matchEntire(command)
    val text = when {
        match != null -> match.groupValues[3].trim()
        command.startsWith("/setinput ") -> command.substring(10).trim()
        command.startsWith("/send ") -> command.substring(6).trim()
        else -> return null
    }
    if (text.isEmpty() || text.startsWith('/')) return null
    if (command.startsWith("/setinput ")) return StAction.Draft(text)
    val speaker = match?.groupValues?.let { it[1].ifEmpty { it[2] } }
    return StAction.Send(if (speaker == null) text else "$speaker: $text", speaker != null)
}
