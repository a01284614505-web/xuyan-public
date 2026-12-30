package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.localFileUrls
import kotlin.uuid.Uuid

/** 收件箱里等待发给模型的一项 */
sealed interface InboxItem {
    val id: Uuid
}

/** 用户输入：等当前这一轮结束后各自开一轮 */
data class QueuedMessage(
    override val id: Uuid = Uuid.random(),
    val parts: List<UIMessagePart>,
    val answer: Boolean = true,
    val isEditing: Boolean = false,
    // Optional in-memory observer; null result means the queued message was withdrawn.
    val reply: CompletableDeferred<String?>? = null,
    val storySource: Uuid? = null,
    val asCharacter: Boolean = false,
    val nativeBranch: List<Uuid>? = null,
    // A fresh in-memory edit lease on each successful begin. The message ID alone is not an edit identity.
    val editToken: Uuid? = null,
) : InboxItem

/** Carries the original conversation and exact edit instance across UI disposal/recomposition. */
data class QueuedMessageEdit(
    val conversationId: Uuid,
    val messageId: Uuid,
    val token: Uuid,
    val parts: List<UIMessagePart>,
)

/**
 * 运行时事件，例如后台命令结束：正在生成时在下一步请求模型前插进这一轮，空闲时单独开一轮。
 * [key] 标识事件来源，来源可以据此撤回已经不需要发送的通知。
 */
data class QueuedNotice(
    override val id: Uuid = Uuid.random(),
    val key: String,
    val notice: UIMessagePart.Notice,
) : InboxItem

data class InboxState(
    val items: List<InboxItem> = emptyList(),
    val paused: Boolean = false,
) {
    val messages: List<QueuedMessage> get() = items.filterIsInstance<QueuedMessage>()
    val notices: List<QueuedNotice> get() = items.filterIsInstance<QueuedNotice>()
}

/** 收件箱决定的下一轮 */
sealed interface InboxTurn {
    /** 发送这条用户输入；要回复时等待中的通知存成它之前的节点 */
    data class Message(val message: QueuedMessage) : InboxTurn

    /** 只有通知在等，单独开一轮；通知在开始时用 [ConversationInbox.takeNotices] 取 */
    data object Notices : InboxTurn
}

internal fun unreferencedQueuedAttachmentUrls(
    previous: QueuedMessage,
    conversations: List<Conversation>,
    pendingMessages: List<QueuedMessage>,
): Set<String> {
    val retainedParts = conversations.flatMap { conversation ->
        conversation.messageNodes.flatMap { node -> node.messages.flatMap { it.parts } }
    } + pendingMessages.flatMap { it.parts }
    return previous.parts.localFileUrls() - retainedParts.localFileUrls()
}

/** Pending input is kept outside conversation history until dispatched. */
class MessageQueuePausedException : IllegalStateException()

/**
 * 会话收件箱：等待发给模型的用户输入和运行时事件，进入会话历史之前都放在这里。
 *
 * 暂停只挡住开始新的一轮；正在进行的一轮仍然会在步骤之间取走通知。
 */
class ConversationInbox {
    private val mutableState = MutableStateFlow(InboxState())
    val state = mutableState.asStateFlow()
    // A later explicit pause must win even while the interruption is joining the old job.
    private var pendingInterruption: Uuid? = null
    // Compatibility only: tokenless callers may complete the first legacy edit of an ID, never a reopen.
    // Keep the first lease identity for this inbox lifetime, including if a message ID is re-enqueued.
    private val firstEdits = mutableMapOf<Uuid, Uuid?>()

    @Synchronized
    fun enqueue(parts: List<UIMessagePart>, answer: Boolean = true, reply: CompletableDeferred<String?>? = null,
        storySource: Uuid? = null, asCharacter: Boolean = false, messageId: Uuid = Uuid.random(),
        nativeBranch: List<Uuid>? = null) {
        if (parts.isEmptyInputMessage() || state.value.items.any { it.id == messageId }) {
            if (reply != null && state.value.messages.any { it.reply === reply }) return
            reply?.complete(null)
            return
        }
        mutableState.value = state.value.copy(
            items = state.value.items + QueuedMessage(
                id = messageId,
                parts = parts.toList(),
                answer = answer,
                reply = reply,
                storySource = storySource,
                asCharacter = asCharacter,
                nativeBranch = nativeBranch,
            ),
        )
    }

    /** Keep the old queue paused. Only this exact item may bypass the pause after cancellation. */
    @Synchronized
    fun insertInterruption(parts: List<UIMessagePart>, messageId: Uuid = Uuid.random()): Uuid {
        val message = QueuedMessage(id = messageId, parts = parts.toList())
        pendingInterruption = message.id
        mutableState.value = state.value.copy(paused = true, items = listOf(message) + state.value.items)
        return message.id
    }

    @Synchronized
    fun takeInterruption(id: Uuid): QueuedMessage? {
        val current = state.value
        val head = current.messages.firstOrNull() ?: return null
        if (pendingInterruption != id || !current.paused || head.id != id || head.isEditing) return null
        pendingInterruption = null
        val rest = current.items.filterNot { it.id == id }
        mutableState.value = current.copy(items = rest, paused = rest.any { it is QueuedMessage })
        return head
    }

    /** 放入一条通知；同一来源已有没发出的通知时原地替换 */
    @Synchronized
    fun post(key: String, notice: UIMessagePart.Notice) {
        val items = state.value.items
        val index = items.indexOfFirst { it is QueuedNotice && it.key == key }
        mutableState.value = state.value.copy(
            items = if (index == -1) {
                items + QueuedNotice(key = key, notice = notice)
            } else {
                items.toMutableList().apply { set(index, (get(index) as QueuedNotice).copy(notice = notice)) }
            },
        )
    }

    /** 撤回还没发出的通知；已经发出的不受影响 */
    @Synchronized
    fun withdraw(key: String) {
        mutableState.value = state.value.copy(
            items = state.value.items.filterNot { it is QueuedNotice && it.key == key },
        )
    }

    /**
     * 取出下一轮：先发用户输入，只剩通知时单独开一轮。
     * 正在编辑的队首挡住后面的用户输入，但不挡通知。
     */
    @Synchronized
    fun takeNext(): InboxTurn? {
        val current = state.value
        if (current.paused) return null
        val head = current.messages.firstOrNull()
        if (head != null && !head.isEditing) {
            mutableState.value = current.copy(items = current.items.filterNot { it.id == head.id })
            return InboxTurn.Message(head)
        }
        return InboxTurn.Notices.takeIf { current.notices.isNotEmpty() }
    }

    /** 取出全部通知，按放入顺序；不受暂停影响 */
    @Synchronized
    fun takeNotices(): List<UIMessagePart.Notice> {
        val current = state.value
        val notices = current.notices
        if (notices.isEmpty()) return emptyList()
        mutableState.value = current.copy(items = current.items.filterNot { it is QueuedNotice })
        return notices.map { it.notice }
    }

    @Synchronized
    fun remove(id: Uuid): InboxItem? {
        val removed = state.value.items.find { it.id == id } ?: return null
        if (pendingInterruption == id) pendingInterruption = null
        mutableState.value = state.value.copy(items = state.value.items.filterNot { it.id == id })
        (removed as? QueuedMessage)?.reply?.complete(null)
        return removed
    }

    // Existing callers still receive a snapshot with a token. Their unbound finish is permitted only for the first legacy edit.
    @Synchronized
    fun beginEdit(id: Uuid): QueuedMessage? = openEdit(id, legacy = true)

    @Synchronized
    fun beginEditLease(conversationId: Uuid, id: Uuid): QueuedMessageEdit? =
        openEdit(id, legacy = false)?.let { QueuedMessageEdit(conversationId, it.id, checkNotNull(it.editToken), it.parts) }

    private fun openEdit(id: Uuid, legacy: Boolean): QueuedMessage? {
        val message = state.value.messages.find { it.id == id && !it.isEditing } ?: return null
        val token = Uuid.random()
        val opened = message.copy(isEditing = true, editToken = token)
        if (!firstEdits.containsKey(id)) firstEdits[id] = token.takeIf { legacy }
        mutableState.value = state.value.copy(
            items = state.value.items.map { if (it.id == id) opened else it },
        )
        return opened
    }

    @Synchronized
    fun finishEdit(
        edit: QueuedMessageEdit,
        parts: List<UIMessagePart>? = null,
        persistReplacement: (List<UIMessagePart>) -> Boolean = { true },
    ): QueuedMessage? = finishEdit(edit.messageId, edit.token, parts, persistReplacement)

    /** Previous snapshot for any accepted finish (including cancel); null means no mutation. */
    @Synchronized
    fun finishEdit(
        id: Uuid,
        token: Uuid,
        parts: List<UIMessagePart>? = null,
        persistReplacement: (List<UIMessagePart>) -> Boolean = { true },
    ): QueuedMessage? {
        val replacement = parts?.toList()
        if (replacement != null && replacement.isEmptyInputMessage()) return null
        val previous = state.value.messages.find { it.id == id && it.isEditing && it.editToken == token } ?: return null
        // Keep the queue blocked until its recovery copy is durable. Another begin/take/remove cannot overtake this edit.
        if (replacement != null && !persistReplacement(replacement)) return null
        mutableState.value = state.value.copy(
            items = state.value.items.map {
                if (it.id == id) {
                    previous.copy(parts = replacement ?: previous.parts, isEditing = false, editToken = null)
                } else {
                    it
                }
            },
        )
        // 取消编辑只释放占位，不能清理原附件。
        return previous
    }

    @Synchronized
    internal fun finishLegacyEdit(
        id: Uuid,
        parts: List<UIMessagePart>?,
        persistReplacement: (List<UIMessagePart>) -> Boolean = { true },
    ): QueuedMessage? = firstEdits[id]?.let { token -> finishEdit(id, token, parts, persistReplacement) }

    /** Unbound callbacks cannot distinguish reopened edits. Only an initial legacy lease is eligible. */
    @Synchronized
    fun finishEdit(id: Uuid, parts: List<UIMessagePart>? = null): QueuedMessage? =
        finishLegacyEdit(id, parts)?.takeIf { parts != null }

    @Synchronized
    fun pause() {
        pendingInterruption = null
        mutableState.value = state.value.copy(paused = true)
        state.value.messages.forEach { it.reply?.completeExceptionally(MessageQueuePausedException()) }
    }

    fun failReplyWaiters(message: String) {
        state.value.messages.forEach {
            it.reply?.completeExceptionally(IllegalStateException(message))
        }
    }

    @Synchronized
    fun resume() {
        pendingInterruption = null
        mutableState.value = state.value.copy(paused = false)
    }
}
