package me.rerere.rikkahub.ui.pages.chat

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal val portraitDefaults = listOf("平静", "开心", "伤心", "生气")
internal const val portraitLimit = 4 * 1024 * 1024

internal fun portraitKey(story: String, character: String, card: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in listOf(story, character, card)) {
        digest.update("${part.length}:".toByteArray())
        digest.update(part.toByteArray())
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun validPortrait(mime: String?, width: Int, height: Int, size: Int) =
    mime in setOf("image/png", "image/jpeg", "image/webp") &&
        width in 1..4096 && height in 1..4096 && width.toLong() * height <= 8_000_000 &&
        size in 1..portraitLimit

/** Actual chat surface, never a setup placeholder. An enabled but missing/invalid image
 * can be repaired in RP settings without taking up space in the conversation. */
internal enum class PortraitDisplay { Hidden, Collapsed, Expanded }

internal fun portraitDisplay(rpEnabled: Boolean, config: PortraitConfig?, hasImage: Boolean, collapsed: Boolean): PortraitDisplay = when {
    !rpEnabled || config?.enabled != true || !hasImage -> PortraitDisplay.Hidden
    collapsed -> PortraitDisplay.Collapsed
    else -> PortraitDisplay.Expanded
}

internal data class PortraitConfig(
    val enabled: Boolean = false,
    val selected: Int = 0,
    val labels: List<String> = portraitDefaults,
) {
    init {
        require(selected in portraitDefaults.indices && labels.size == portraitDefaults.size)
        require(labels.all { it.isNotBlank() && it.length <= 16 && it.none(Char::isISOControl) })
    }

    fun rename(label: String) = copy(labels = labels.toMutableList().apply { set(selected, label.trim()) })

    fun write(output: OutputStream) {
        with(DataOutputStream(output)) {
            writeBoolean(enabled)
            writeByte(selected)
            labels.forEach { writeUTF(it) }
            flush()
        }
    }

    companion object {
        fun read(input: InputStream) = with(DataInputStream(input)) {
            PortraitConfig(readBoolean(), readUnsignedByte(), List(portraitDefaults.size) { readUTF() })
        }
    }
}

internal fun InputStream.portraitBytes(): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count == -1) break
        require(count > 0 && output.size() + count <= portraitLimit)
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
