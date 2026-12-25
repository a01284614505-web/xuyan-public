package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.WorkspaceFileEntry
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

@Serializable
data class NotebookStamp(val path: String, val size: Long, val modified: Long, val missing: Boolean = false) {
    val name get() = path.substringAfterLast('/')
    companion object {
        fun of(entry: WorkspaceFileEntry): NotebookStamp = NotebookStamp(entry.path, entry.sizeBytes, entry.updatedAt)
    }
}

@Serializable
data class NotebookIndex(val entries: List<NotebookStamp>, val syncedAt: Long)

@Serializable
data class NotebookBody(
    val remote: String? = null,
    val stamp: NotebookStamp? = null,
    val syncedAt: Long = 0,
    val draft: String? = null,
    val draftBaseHash: String? = null,
    val remoteMissing: Boolean = false,
) {
    val visibleText: String? get() = draft ?: remote
    val conflict: Boolean get() = draft != null && (remoteMissing || hashNote(remote) != draftBaseHash) && draft != remote

    /** Refreshing remote content must never replace an offline edit. */
    fun refreshed(text: String, revision: NotebookStamp, now: Long): NotebookBody = copy(
        remote = text, stamp = revision, syncedAt = now, remoteMissing = false,
        draft = draft.takeUnless { it == text },
        draftBaseHash = draftBaseHash.takeUnless { draft == text },
    )

    fun edited(text: String, baseHash: String?): NotebookBody =
        if (remote == text && !remoteMissing) copy(draft = null, draftBaseHash = null)
        else copy(draft = text, draftBaseHash = if (draft != null) draftBaseHash else baseHash)
}

internal fun hashNote(text: String?): String? = text?.let {
    MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8)).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
}

/** Only direct, safe Markdown children of notes/ are eligible. Never cache arbitrary workspace files. */
internal fun isNotebookPath(path: String): Boolean {
    val name = path.removePrefix("notes/")
    return path.startsWith("notes/") && name.isNotBlank() && name.length <= 255 && '/' !in name && '\\' !in name &&
        !name.startsWith('.') && name == name.trim() && name.none { it.isISOControl() } &&
        name.endsWith(".md", ignoreCase = true)
}

/**
 * Durable, app-private cache. A workspace ID alone is insufficient because the same ID may be
 * rebound to another SSH server/directory. Namespaces use hashes; credentials are not written.
 * This directory is outside workspace files, skills, memory, and Android backup.
 */
class NotebookCache(private val root: File) {
    private val lock = Any()
    private val deletedIds = HashSet<String>()
    private val json = Json { ignoreUnknownKeys = true }

    internal fun workspaceKey(workspace: WorkspaceEntity): String? {
        if (!workspace.isSsh()) return hashNote(workspace.type + "\u0000" + workspace.root)
        val ssh = workspace.sshSettings() ?: return null
        // Include connection identity and approved host keys, but not credential values.
        val jump = ssh.jumpHost
        return hashNote(listOf(
            workspace.type, workspace.root, ssh.host, ssh.port, ssh.username, ssh.remoteDir, ssh.hostKey,
            jump?.host, jump?.port, jump?.username, jump?.hostKey,
        ).joinToString("\u0000"))
    }

    private fun directory(workspace: WorkspaceEntity): File {
        require(workspace.id !in deletedIds) { "Workspace has been deleted" }
        val key = requireNotNull(workspaceKey(workspace))
        return File(File(root, requireNotNull(hashNote(workspace.id))), key)
    }

    private fun file(workspace: WorkspaceEntity, path: String): File {
        require(isNotebookPath(path))
        return File(directory(workspace), "${hashNote(path)}.json")
    }

    private fun readText(file: File): String? =
        if (!file.exists() || file.length() > MAX_RECORD_BYTES) null else file.readText()

    private fun write(file: File, text: String) {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_RECORD_BYTES)
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val temp = File.createTempFile(".notebook-", ".tmp", file.parentFile)
        try {
            temp.outputStream().use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    suspend fun index(workspace: WorkspaceEntity): NotebookIndex? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (workspace.id in deletedIds) null else runCatching {
                readText(File(directory(workspace), "index.json"))?.let { json.decodeFromString<NotebookIndex>(it) }
            }.getOrNull()
        }
    }

    suspend fun putIndex(workspace: WorkspaceEntity, index: NotebookIndex) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            write(File(directory(workspace), "index.json"), json.encodeToString(index))
        }
    }

    suspend fun body(workspace: WorkspaceEntity, path: String): NotebookBody? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (workspace.id in deletedIds) null else readText(file(workspace, path))?.let { json.decodeFromString<NotebookBody>(it) }
        }
    }

    suspend fun update(workspace: WorkspaceEntity, path: String, change: (NotebookBody) -> NotebookBody): NotebookBody =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val destination = file(workspace, path)
                val before = readText(destination)?.let { json.decodeFromString<NotebookBody>(it) } ?: NotebookBody()
                val after = change(before)
                require((after.remote?.toByteArray()?.size ?: 0) <= MAX_NOTE_BYTES)
                require((after.draft?.toByteArray()?.size ?: 0) <= MAX_NOTE_BYTES)
                write(destination, json.encodeToString(after))
                after
            }
        }

    suspend fun discard(workspaceId: String) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            deletedIds.add(workspaceId)
            File(root, requireNotNull(hashNote(workspaceId))).deleteRecursively()
        }
    }

    companion object {
        const val MAX_NOTE_BYTES = 512 * 1024
        // JSON escaping can grow each of two 512 KiB strings by up to six times.
        private const val MAX_RECORD_BYTES = 8L * 1024 * 1024
    }
}
