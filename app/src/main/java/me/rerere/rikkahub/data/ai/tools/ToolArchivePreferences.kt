package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import me.rerere.ai.provider.ToolResultArchive
import java.io.File
import kotlin.uuid.Uuid

/** Separate app-private preferences; changing a cache limit is not an API/model setting. */
internal object ToolArchivePreferences {
    private const val PREFS = "tool-archive"
    private const val CAPACITY = "capacity-mib"
    fun root(context: Context) = File(context.noBackupFilesDir, "tool-result-archive-v1")
    fun legacy(context: Context) = File(context.noBackupFilesDir, "search-result-pages")
    fun capacityMiB(context: Context): Int = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getInt(CAPACITY, 64).coerceIn(8, 512)

    fun setCapacityMiB(context: Context, size: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(CAPACITY, size.coerceIn(8, 512)).apply()
        // Apply the cap now, not only on the next tool call.
        val archive = forConversation(context, Uuid.random(), Uuid.random())
        archive.trim()
    }

    fun forConversation(context: Context, conversation: Uuid, assistant: Uuid) =
        ToolResultArchive(root(context), conversation, assistant,
            limitBytes = { capacityMiB(context).toLong() * ToolResultArchive.MIB },
            legacySearchRoot = legacy(context))

    fun bytesUsed(context: Context) = ToolResultArchive.diskUsage(root(context), legacy(context))
    fun clear(context: Context) = ToolResultArchive.clear(root(context), legacy(context))
}
