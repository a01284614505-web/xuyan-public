package me.rerere.rikkahub.data.draft

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.localFileUrls
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.uuid.Uuid

/** Input only: never include history edits, model reasoning, tool results or RP story records. */
@Serializable
data class ComposerDraft(
    val text: String = "",
    val attachments: List<UIMessagePart> = emptyList(),
    val quote: ReplyQuote? = null,
) {
    val isEmpty: Boolean get() = text.isEmpty() && attachments.isEmpty() && quote == null

    companion object {
        fun fromParts(parts: List<UIMessagePart>) = ComposerDraft(
            text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text },
            attachments = parts.filterNot { it is UIMessagePart.Text },
        )
    }
}

@Serializable
internal data class PendingComposerDraft(val messageId: String, val content: ComposerDraft)

@Serializable
internal data class ComposerDraftRecord(
    val active: ComposerDraft = ComposerDraft(),
    val pending: List<PendingComposerDraft> = emptyList(),
)

internal interface DraftStorage {
    fun read(key: String): String?
    fun keys(): Set<String>
    fun write(key: String, value: String?, durable: Boolean): Boolean
}

private class PreferencesDraftStorage(private val preferences: SharedPreferences) : DraftStorage {
    override fun read(key: String): String? = preferences.getString(key, null)
    override fun keys(): Set<String> = preferences.all.keys
    override fun write(key: String, value: String?, durable: Boolean): Boolean {
        val edit = preferences.edit()
        if (value == null) edit.remove(key) else edit.putString(key, value)
        if (durable) return edit.commit()
        edit.apply()
        return true
    }
}

/** Each app-private key belongs to exactly one conversation UUID. Pending submissions are
 * recovery copies, not instructions to send anything automatically after a process restart. */
class ComposerDraftStore internal constructor(
    private val storage: DraftStorage,
    private val runtime: Runtime = Runtime(),
) {
    internal class Runtime {
        val lock = Any()
        val live = mutableSetOf<Pair<String, String>>()
        val failed = mutableSetOf<Pair<String, String>>()
        val changes = MutableSharedFlow<Uuid>(extraBufferCapacity = 64)
    }

    val recoveryChanges = runtime.changes.asSharedFlow()

    constructor(context: Context) : this(
        PreferencesDraftStorage(context.applicationContext.getSharedPreferences(
            PREFERENCES, Context.MODE_PRIVATE,
        )),
        processRuntime,
    )

    private fun read(key: String): ComposerDraftRecord =
        storage.read(key)?.let { runCatching { JsonInstant.decodeFromString<ComposerDraftRecord>(it) }.getOrNull() }
            ?: ComposerDraftRecord()

    private fun write(key: String, record: ComposerDraftRecord, durable: Boolean = false): Boolean {
        val data = if (record.active.isEmpty && record.pending.isEmpty()) null
            else JsonInstant.encodeToString(ComposerDraftRecord.serializer(), record)
        if (!durable && storage.read(key) == data) return true
        return storage.write(key, data, durable)
    }

    fun active(conversationId: Uuid): ComposerDraft = synchronized(runtime.lock) {
        read(conversationId.toString()).active
    }

    fun isPending(conversationId: Uuid, messageId: Uuid): Boolean = synchronized(runtime.lock) {
        read(conversationId.toString()).pending.any { it.messageId == messageId.toString() }
    }

    fun hasDraft(conversationId: Uuid): Boolean = synchronized(runtime.lock) {
        val record = read(conversationId.toString())
        !record.active.isEmpty || record.pending.isNotEmpty()
    }

    fun save(conversationId: Uuid, draft: ComposerDraft, durable: Boolean = false): Boolean =
        synchronized(runtime.lock) {
            val key = conversationId.toString()
            write(key, read(key).copy(active = draft), durable)
        }

    /** Persist recovery copy before surrendering control of text to the asynchronous inbox. */
    fun beginSubmission(conversationId: Uuid, messageId: Uuid, draft: ComposerDraft): Boolean =
        synchronized(runtime.lock) {
            val key = conversationId.toString()
            val message = messageId.toString()
            val old = read(key)
            val next = old.copy(
                active = ComposerDraft(),
                pending = old.pending.filterNot { it.messageId == message } + PendingComposerDraft(message, draft),
            )
            if (!write(key, next, durable = true)) {
                write(key, old, durable = false)
                return@synchronized false
            }
            runtime.live += key to message
            true
        }

    /** Synchronous rejection: the editor still owns the text. */
    fun rejectSubmission(conversationId: Uuid, messageId: Uuid, current: ComposerDraft) =
        synchronized(runtime.lock) {
            val key = conversationId.toString()
            val message = messageId.toString()
            runtime.live -= key to message
            runtime.failed -= key to message
            val old = read(key)
            write(key, old.copy(active = current, pending = old.pending.filterNot { it.messageId == message }), true)
        }

    /** The original user node was durably flushed, or the queued item was explicitly removed. */
    fun completeSubmission(conversationId: Uuid, messageId: Uuid): Unit = synchronized(runtime.lock) {
        val key = conversationId.toString()
        val message = messageId.toString()
        runtime.live -= key to message
        runtime.failed -= key to message
        val old = read(key)
        if (old.pending.any { it.messageId == message }) {
            write(key, old.copy(pending = old.pending.filterNot { it.messageId == message }), true)
        }
    }

    fun updatePending(conversationId: Uuid, messageId: Uuid, parts: List<UIMessagePart>) {
        commitPendingEdit(conversationId, messageId, parts)
    }

    /** Update only the exact pending recovery copy. No recovery record means in-memory-only input (e.g. voice).
     * On durable failure keep the old pending and active drafts; the inbox must not release the edit lease. */
    fun commitPendingEdit(conversationId: Uuid, messageId: Uuid, parts: List<UIMessagePart>): Boolean =
        synchronized(runtime.lock) {
            val key = conversationId.toString()
            val old = read(key)
            if (old.pending.none { it.messageId == messageId.toString() }) return@synchronized true
            val next = old.copy(pending = old.pending.map {
                if (it.messageId == messageId.toString()) it.copy(content = ComposerDraft.fromParts(parts)) else it
            })
            val committed = try { write(key, next, durable = true) } catch (_: Exception) { false }
            if (committed) true else {
                // SharedPreferences.commit may fail after its in-memory map changed; restore the original snapshot.
                try { write(key, old, durable = false) } catch (_: Exception) { /* keep queue edit active */ }
                false
            }
        }

    /** Cancelled or failed before durable user-node persistence. Expose the recovery copy to the
     * active editor; when no editor is mounted it will be recovered next time this chat opens. */
    fun failSubmission(conversationId: Uuid, messageId: Uuid): Unit = synchronized(runtime.lock) {
        val key = conversationId.toString()
        val message = messageId.toString()
        if (read(key).pending.none { it.messageId == message }) return@synchronized
        runtime.live -= key to message
        runtime.failed += key to message
        runtime.changes.tryEmit(conversationId)
    }

    /** Compare stable message IDs, not textual equality. A recovered item is an editable draft,
     * prepended to any newer active text. Items still running remain owned by the inbox. */
    fun recover(conversationId: Uuid, persistedMessageIds: Set<Uuid>, current: ComposerDraft): ComposerDraft =
        synchronized(runtime.lock) {
            val key = conversationId.toString()
            val old = read(key)
            val live = old.pending.filter { (key to it.messageId) in runtime.live }
            val settled = old.pending - live.toSet()
            val recovered = settled.filter {
                (key to it.messageId) in runtime.failed ||
                    persistedMessageIds.none { id -> id.toString() == it.messageId }
            }.map { it.content }
            val merged = when {
                recovered.isEmpty() -> current
                current.isEmpty && recovered.size == 1 -> recovered.single()
                else -> ComposerDraft(
                    text = (recovered + current).map { it.text }.filter { it.isNotEmpty() }.joinToString("\n\n"),
                    // The editor supports one source. Discard conflicting references, never flatten them.
                    quote = (recovered + current).mapNotNull { it.quote }.distinct().singleOrNull()
                        ?.takeIf { it.conversation == key },
                    attachments = (recovered + current).flatMap { it.attachments },
                )
            }
            if (write(key, ComposerDraftRecord(merged, live), true)) {
                settled.forEach { runtime.failed -= key to it.messageId }
                merged
            } else current
        }

    fun referencedFileUrls(): Set<String> = synchronized(runtime.lock) {
        storage.keys().flatMap { key ->
            val record = read(key)
            (record.active.attachments + record.pending.flatMap { it.content.attachments }).localFileUrls()
        }.toSet()
    }

    fun discard(conversationId: Uuid) = synchronized(runtime.lock) {
        val key = conversationId.toString()
        runtime.live.removeAll { it.first == key }
        runtime.failed.removeAll { it.first == key }
        storage.write(key, null, true)
    }

    companion object {
        private const val PREFERENCES = "chat_composer_drafts"
        private val processRuntime = Runtime()
    }
}
