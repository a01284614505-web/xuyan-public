package me.rerere.rikkahub.data.plugin

import me.rerere.document.LocalDocument
import me.rerere.document.LocalDocument.bounded
import java.io.InputStream

/** v1 packages use a canonical, fixed-order encoding. No executable payload or extra keys. */
internal object DocumentPlugin {
    const val ID = "xuyan.document.v1"
    const val MANIFEST = """{"schema":1,"id":"xuyan.document","version":1,"capability":"document.convert","input":["pdf","docx","md","txt"],"output":["text","md","txt","docx"],"permissions":["read-selected","create-selected"]}"""

    enum class State { ABSENT, DISABLED, ENABLED }

    fun install(input: InputStream): State {
        val manifest = input.bounded(4096).decodeToString(throwOnInvalidSequence = true)
        require(manifest.trim(' ', '\n', '\r', '\t') == MANIFEST)
        return State.ENABLED
    }

    fun applyDraft(previous: String, preview: String, replace: Boolean): String {
        LocalDocument.validate(preview)
        return if (replace || previous.isEmpty()) preview else "$previous\n\n$preview"
    }
}
