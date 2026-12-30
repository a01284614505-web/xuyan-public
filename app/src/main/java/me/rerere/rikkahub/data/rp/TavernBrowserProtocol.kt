package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*

internal sealed interface TavernBrowserMessage {
    data object Ready : TavernBrowserMessage
    data class Notice(val text: String) : TavernBrowserMessage
    /** Layout reports are untrusted display hints, never gesture or mutation authority. */
    data class Layout(val height: Int, val canScrollUp: Boolean, val canScrollDown: Boolean, val activeControl: Boolean) : TavernBrowserMessage
    data class Proposal(val sequence: Int, val mutation: TavernPageMutation?, val draft: String?, val send: StAction.Send?, val review: JsonObject? = null) : TavernBrowserMessage
}

/** Strict data-only protocol: no method names, file paths, tools, callbacks or string evaluation. */
internal object TavernBrowserProtocol {
    private const val MAX = 262144
    private fun shallow(raw: String): Boolean {
        var depth = 0; var quoted = false; var escaped = false
        for (c in raw) {
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '[','{' -> if (++depth > 40) return false
                ']','}' -> if (--depth < 0) return false
            }
        }
        return depth == 0 && !quoted
    }
    fun parse(raw: String, session: String, interactive: Boolean): TavernBrowserMessage? {
        if (raw.length !in 1..MAX || raw.encodeToByteArray().size > MAX || !shallow(raw)) return null
        return try {
            val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return null
            fun string(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (obj["v"] != JsonPrimitive(1) || string("session") != session) return null
            val base = setOf("v","session","kind")
            when (string("kind")) {
                "ready" -> TavernBrowserMessage.Ready.takeIf { obj.keys == base }
                "notice" -> if (obj.keys == base + "text")
                    string("text")?.takeIf { it.length <= 240 }?.let { TavernBrowserMessage.Notice(it.filterNot(Char::isISOControl)) } else null
                "layout" -> {
                    if (obj.keys != base + setOf("height","up","down","control")) return null
                    val height = (obj["height"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                        ?.takeIf { it in 1..100_000 } ?: return null
                    fun boolean(name: String) = (obj[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                    TavernBrowserMessage.Layout(height, boolean("up") ?: return null,
                        boolean("down") ?: return null, boolean("control") ?: return null)
                }
                "proposal" -> {
                    if (obj.keys.any { it !in base + setOf("seq","mutation","draft","send") }) return null
                    val seq = (obj["seq"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..1_000_000 } ?: return null
                    val review = obj["mutation"]?.let { it as? JsonObject ?: return null }
                    val mutation = review?.let { TavernPageMutation.parse(it) }
                    val draft = obj["draft"]?.let { string("draft")?.takeIf { text ->
                        text.length in 1..4096 && text.isNotBlank() && !text.trimStart().startsWith("/") &&
                            text.none(Char::isISOControl)
                    } ?: return null }
                    val send = obj["send"]?.let { parseStAction(string("send") ?: return null) as? StAction.Send ?: return null }
                    if (!interactive && (mutation != null || send != null)) return null
                    if (draft != null && send != null || mutation == null && draft == null && send == null) return null
                    TavernBrowserMessage.Proposal(seq,mutation,draft,send,review)
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }
}

/** Independent native one-use ticket. A page event/postMessage cannot arm it. */
internal class TavernBrowserGestureGate(private val validityMs: Long = 2500) {
    private var armedAt = -1L
    private var lastSequence = 0
    private var pending = false
    fun arm(now: Long) { if (!pending) armedAt = now }
    fun invalidate() { armedAt = -1L }
    fun accept(sequence: Int, now: Long): Boolean {
        if (pending || armedAt < 0 || now - armedAt !in 0L..validityMs || sequence <= lastSequence) return false
        armedAt = -1L; lastSequence = sequence; pending = true
        return true
    }
    fun clear() { pending = false; armedAt = -1 }
}
