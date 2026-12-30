package me.rerere.rikkahub.service

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.finishReasoning
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.cancelInterruptedTools
import me.rerere.rikkahub.data.model.deleteMessage
import me.rerere.rikkahub.data.model.canBindChatWorld
import me.rerere.rikkahub.data.model.cleanHistory
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

private const val TAG = "ConversationSession"
private const val IDLE_TIMEOUT_MS = 5_000L

/** 会话的持久化，由 ChatService 实现 */
interface ConversationStore {
    /**
     * 落库前对会话的补全（比如把助手配置固定到会话上），结果同样写回内存。
     * 返回的变换在最新状态上原子执行，不能挂起。
     */
    suspend fun prepareWrite(): (Conversation) -> Conversation

    /** [previous] 是上次落库或加载时的状态，从未落库的新会话为 null */
    suspend fun write(previous: Conversation?, current: Conversation)

    /** Signal when the history transaction has committed, before any derived work. */
    suspend fun writeTracked(previous: Conversation?, current: Conversation, onCommitted: () -> Unit) {
        write(previous, current)
        onCommitted()
    }
}

/**
 * 一个会话在内存中的状态，加载之后它就是唯一的权威：所有修改都在最新状态上做变换，
 * 落库时写入内存此刻的内容，不接受外部传入的整份快照，数据库里的旧版本也不会再读回来覆盖内存。
 */
class ConversationSession(
    val id: Uuid,
    initial: Conversation,
    private val scope: CoroutineScope,
    private val store: ConversationStore,
    private val onIdle: (Uuid) -> Unit,
    private val onGenerationFinished: (Uuid, Throwable?) -> Unit = { _, _ -> },
) {
    // Background-only loading must not be treated as a user leaving a conversation (memory trigger).
    @Volatile
    internal var notifyOnRemoval = true

    // 会话状态
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<Conversation> = _state.asStateFlow()
    private val initializationMutex = Mutex()
    private val writeMutex = Mutex()
    // A replacement may have identical contents and therefore no StateFlow emission.
    private val _pageOwner = MutableStateFlow(Any())
    internal val pageOwner = _pageOwner.asStateFlow()
    @Volatile private var configDraftSaving = false

    @Volatile
    var isInitialized = false
        private set

    // 上次落库、加载或新建时的状态，内存还是这个实例就说明没有要落库的修改；只在 writeMutex 内修改
    private var lastWritten: Conversation = initial

    @Volatile
    var existsInDatabase = false
        private set

    // 每次 [replace] 加一：跨挂起点的操作据此发现会话已经被删除或整条换掉，不再把结果写进去
    @Volatile
    var incarnation = 0
        private set

    val inbox = ConversationInbox()
    internal val imageMutex = Mutex()
    internal val tavernEventMutex = Mutex()
    @Volatile
    internal var tavernCompletedReplyId: Uuid? = null

    @Volatile
    internal var duplexRunning = false
    internal val duplexUnread = MutableStateFlow<Set<Uuid>>(emptySet())
    internal val duplexInputKnown = MutableStateFlow<Set<Uuid>>(emptySet())
    // Only explicit chat UI/Web references; background digest or memory jobs do not extend realtime waiting.
    internal val duplexViewCount = MutableStateFlow(0)

    /**
     * A sent user message is history immediately, even while a reply is being generated.
     * Serialize with other writes/deletion, and use the message ID to acknowledge only
     * submissions that actually reached the model's request snapshot.
     */
    internal suspend fun appendDuplexInput(
        expectedIncarnation: Int,
        message: me.rerere.ai.ui.UIMessage,
        answer: Boolean,
        authorized: () -> Boolean,
    ): Boolean {
        val prepare = store.prepareWrite()
        return writeMutex.withLock {
            var inserted = false
            synchronized(this) {
                if (!isInitialized || incarnation != expectedIncarnation || !authorized()) return@withLock false
                if (state.value.messageNodes.none { node -> node.messages.any { it.id == message.id } }) {
                    update {
                        it.upsertMessage(message.id, message.copy(duplexSendOnly = !answer)).copy(updateAt = Instant.now(), chatSuggestions = emptyList())
                    }
                    inserted = true
                }
            }
            // Publish a new input only when the history transaction is committed. A failed
            // write must not start an extra provider request for an unsaved composer draft.
            var committed = false
            fun publishCommitted() {
                if (committed) return
                committed = true
                if (!inserted) return // Duplicate composer ID: never answer the second time.
                synchronized(this) {
                    duplexInputKnown.update { it + message.id }
                    // Stop can pause the inbox while a history write is still in flight.
                    // Keep the user's durable message, but do not auto-answer after Stop.
                    if (answer && !inbox.state.value.paused) duplexUnread.update { it + message.id }
                }
            }
            try {
                withContext(NonCancellable) {
                    flushLocked(prepare, onCommitted = ::publishCommitted)
                    publishCommitted()
                }
            } catch (e: Exception) {
                if (inserted && !committed) {
                    // Only remove this failed submission; a concurrently produced tool
                    // result or another history change must survive the rollback.
                    update { latest -> latest.deleteMessage(message.id) ?: latest }
                }
                throw e
            }
            true
        }
    }

    /** The UI starts this coroutine undispatched while accepting a send. Its lock is acquired
     * or queued before acceptance returns, so a tool-boundary waiter cannot overtake it. */
    internal suspend fun appendDuplexSubmission(
        expectedIncarnation: Int,
        message: me.rerere.ai.ui.UIMessage,
        answer: Boolean,
        authorized: () -> Boolean,
        afterPersist: suspend () -> Unit = {},
    ): Boolean = tavernEventMutex.withLock {
        appendDuplexInput(expectedIncarnation, message, answer, authorized).also { accepted ->
            if (accepted) afterPersist()
        }
    }

    /** This is called by the real agent loop after the WHOLE tool batch completed and
     * before the next provider request. Wait for sends accepted during that batch to finish
     * writing under the same FIFO mutex, then choose the next immutable history snapshot. */
    internal suspend fun pauseDuplexAtToolBoundary(step: DuplexStep, message: me.rerere.ai.ui.UIMessage): Boolean =
        tavernEventMutex.withLock {
            if (!step.hasIncomingInput(duplexUnread.value, state.value.currentMessages) || inbox.state.value.paused ||
                message.getTools().isEmpty() || message.getTools().any { !it.isExecuted }) return@withLock false
            step.yieldedToolMessageId = message.id
            true
        }

    /** An explicitly completed approval can resume after process death. The already
     * visible suffix is not re-sent as a new message, and send-only intent survives. */
    @Synchronized
    internal fun restoreDuplexApprovalSuffix(resumeNodeId: Uuid) {
        val current = state.value
        val index = current.messageNodes.indexOfFirst { it.id == resumeNodeId }
        if (index < 0) return
        val suffix = current.currentMessages.drop(index + 1).filter {
            it.role == me.rerere.ai.core.MessageRole.USER && !it.isSynthetic
        }
        val restored = suffix.filter { it.id !in duplexInputKnown.value && !it.duplexSendOnly }.map { it.id }
        if (restored.isNotEmpty()) duplexUnread.update { it + restored }
        duplexInputKnown.update { it + suffix.map { message -> message.id } }
    }

    /**
     * 页面切换和 SSE 重连只加载一次。[load] 返回 null 表示数据库里没有这个会话，改用 [create] 新建。
     * 加载完成前会话不接受修改，所以不会出现加载结果覆盖新内容的情况。
     */
    suspend fun initialize(
        load: suspend () -> Conversation?,
        create: suspend () -> Conversation = { throw IllegalStateException("Conversation $id not found") },
    ) {
        initializationMutex.withLock {
            if (isInitialized) return
            val loaded = load()
            val conversation = loaded ?: create()
            require(conversation.id == id)
            writeMutex.withLock {
                lastWritten = conversation
                existsInDatabase = loaded != null
            }
            synchronized(this) {
                _state.value = conversation
                isInitialized = true
            }
        }
    }

    /** 在最新状态上修改会话，只改内存；需要落库时之后调用 [flush] */
    fun update(transform: (Conversation) -> Conversation): Conversation = checkNotNull(tryUpdate(transform))

    /** 同 [update]，[transform] 返回 null 表示没什么可改的，这时不修改并返回 null */
    @Synchronized
    fun tryUpdate(transform: (Conversation) -> Conversation?): Conversation? {
        check(isInitialized) { "Conversation $id is not loaded yet" }
        check(!configDraftSaving) { "正在保存会话配置，请保存结束后再修改。" }
        val updated = transform(_state.value) ?: return null
        require(updated.id == id)
        _state.value = updated
        return updated
    }

    /**
     * 把内存此刻的状态落库。落库串行执行，每次都读取最新状态，后执行的一定带着更新的内容；
     * 和上次落库相比没有修改，或者是还没内容的新会话时不写。
     */
    suspend fun flush(): Conversation {
        if (!isInitialized) return state.value
        return writeMutex.withLock { flushLocked() }
    }

    /** The empty draft session must exist in history so its local input is reachable. */
    suspend fun flushComposerDraft(shouldPersist: () -> Boolean = { true }): Conversation {
        if (!isInitialized) return state.value
        return writeMutex.withLock {
            if (shouldPersist()) flushLocked(allowEmpty = true) else state.value
        }
    }

    /** Shared flush implementation; callers must hold writeMutex. */
    private suspend fun flushLocked(
        prepare: ((Conversation) -> Conversation)? = null,
        allowEmpty: Boolean = false,
        onCommitted: (() -> Unit)? = null,
    ): Conversation {
        val latest = state.value
        if (latest === lastWritten && (!allowEmpty || existsInDatabase)) return latest
        // 普通空白会话不落库；已保存的 RP 预设即使没有消息也要持久化。
        if (!allowEmpty && !existsInDatabase && latest.title.isBlank() && latest.messageNodes.isEmpty() && latest.config?.rp?.preset == null && latest.config?.rp?.card == null && latest.config?.rp?.world == null && latest.config?.chatWorld == null) return latest
        val current = update(prepare ?: store.prepareWrite())
        val previous = lastWritten.takeIf { existsInDatabase }
        if (onCommitted == null) store.write(previous, current)
        else store.writeTracked(previous, current, onCommitted)
        lastWritten = current
        existsInDatabase = true
        return current
    }

    /** Commit a generated checkpoint under the persistence lock; cancellation before commit leaves it untouched. */
    internal suspend fun commitCompression(
        expectedIncarnation: Int,
        transform: (Conversation) -> Conversation,
    ) {
        val caller = currentCoroutineContext()
        val prepare = store.prepareWrite()
        writeMutex.withLock {
            caller.ensureActive()
            // Finish or roll back persistence under the same lock, even when Stop cancels the caller.
            withContext(NonCancellable) {
                val (before, updated) = synchronized(this@ConversationSession) {
                    caller.ensureActive()
                    check(incarnation == expectedIncarnation)
                    val before = state.value
                    before to update(transform)
                }
                try {
                    flushLocked(prepare)
                    caller.ensureActive()
                } catch (e: Exception) {
                    // Restore only our own checkpoint changes; concurrent user edits win.
                    update { latest ->
                        val oldNodes = before.messageNodes.associateBy { it.id }
                        val changed = updated.messageNodes.filter { it != oldNodes[it.id] }.associateBy { it.id }
                        latest.copy(
                            messageNodes = latest.messageNodes.mapNotNull { node ->
                                val installed = changed[node.id]?.currentMessage
                                if (installed == null) return@mapNotNull node
                                val installedIndex = node.messages.indexOfFirst {
                                    it.id == installed.id && it.parts == installed.parts
                                }
                                if (installedIndex < 0) return@mapNotNull node
                                val old = oldNodes[node.id]
                                if (old == null) {
                                    val remaining = node.messages.filterIndexed { index, _ -> index != installedIndex }
                                    if (remaining.isEmpty()) null else node.copy(
                                        messages = remaining,
                                        selectIndex = (node.selectIndex - if (node.selectIndex >= installedIndex) 1 else 0)
                                            .coerceIn(remaining.indices),
                                    )
                                } else {
                                    node.copy(messages = node.messages.mapIndexed { index, message ->
                                        if (index == installedIndex) {
                                            message.copy(
                                                parts = old.currentMessage.parts,
                                                translation = if (message.translation == installed.translation) {
                                                    old.currentMessage.translation
                                                } else message.translation,
                                            )
                                        } else message
                                    })
                                }
                            },
                            chatSuggestions = if (latest.chatSuggestions == updated.chatSuggestions) {
                                before.chatSuggestions
                            } else latest.chatSuggestions,
                        )
                    }
                    // A store can fail after its DB transaction (e.g. indexing); also restore durable history.
                    try {
                        flushLocked(prepare)
                    } catch (restoreError: Exception) {
                        e.addSuppressed(restoreError)
                    }
                    throw e
                }
            }
        }
    }

    @Synchronized
    internal fun <T> withHybridTarget(expected: Conversation, block: () -> T): T {
        check(isInitialized && state.value === expected && canStartNextTurn &&
            activeJobs.isEmpty() && submittingMessage == null && inbox.state.value.items.isEmpty() &&
            !duplexRunning && duplexUnread.value.isEmpty()) { "会话已变化或正在处理任务，请重新选择" }
        return block()
    }

    internal suspend fun commitChatWorld(
        expected: Conversation,
        world: me.rerere.rikkahub.data.rp.RpWorld?,
        bind: (Conversation) -> Conversation,
    ) {
        commitConfigDraft(expected) { current ->
            check(current.canBindChatWorld())
            val bound = bind(current)
            bound.copy(config = checkNotNull(bound.config).copy(chatWorld = world))
        }
    }

    internal suspend fun commitRpDraft(onCommitted: (Conversation) -> Unit = {}, transform: (Conversation) -> Conversation) {
        commitConfigDraft(null, onCommitted = onCommitted, transform = transform)
    }

    /**
     * A user can explicitly save metadata on a genuine, still-open empty composer.
     * An old ID alone is not permission to insert/revive a deleted chat. If the
     * first normal insert wins while this edit waits, use the existing row path.
     */
    internal suspend fun updateExplicitColumn(
        transform: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
        expectedIncarnation: Int,
        expectedTarget: Conversation?,
        allowDraftInsert: Boolean,
    ): Boolean {
        if (!existsInDatabase && allowDraftInsert && expectedTarget != null) {
            val inserted = commitConfigDraft(
                expected = null,
                admit = {
                    if (incarnation != expectedIncarnation) false
                    else {
                        it.requireChatMetadataTarget(expectedTarget)
                        !existsInDatabase
                    }
                },
                transform = transform,
            )
            if (inserted) return true
        }
        return updateMetadata(
            transform = transform,
            persist = persist,
            expectedIncarnation = expectedIncarnation,
            admit = {
                it.requireChatMetadataTarget(expectedTarget)
                check(existsInDatabase) { "会话已不存在，保存未完成，请重新打开会话。" }
            },
        )
    }

    /**
     * Keep a configuration draft private until its history/metadata transaction commits.
     * Admission and publication use the session monitor, but no suspend call holds that monitor.
     * The write mutex serializes competing durable operations. New generation and direct in-memory
     * edits are fenced for the duration; old state remains intact if Room rejects the draft.
     */
    private suspend fun commitConfigDraft(
        expected: Conversation?,
        admit: (Conversation) -> Boolean = { true },
        onCommitted: (Conversation) -> Unit = {},
        transform: (Conversation) -> Conversation,
    ): Boolean {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val prepare = store.prepareWrite()
        return writeMutex.withLock {
            val (before, draft) = synchronized(this) {
                caller.ensureActive()
                val before = state.value
                if (!admit(before)) return@withLock false
                withHybridTarget(expected ?: before) {
                    val draft = prepare(transform(before))
                    require(draft.id == id)
                    configDraftSaving = true
                    before to draft
                }
            }
            try {
                // A cancellation before admission writes nothing; once admitted make the single
                // transaction and its publication inseparable, including a post-commit derived failure.
                withContext(NonCancellable) {
                    val previous = lastWritten.takeIf { existsInDatabase }
                    var committed = false
                    fun publish() {
                        if (committed) return
                        committed = true
                        synchronized(this@ConversationSession) {
                            check(state.value === before) { "Configuration save admission changed unexpectedly" }
                            _state.value = draft
                            lastWritten = draft
                            existsInDatabase = true
                        }
                        onCommitted(draft)
                    }
                    store.writeTracked(previous, draft, ::publish)
                    publish()
                }
            } finally {
                synchronized(this) { configDraftSaving = false }
            }
            caller.ensureActive()
            true
        }
    }

    /** Durable selected-completion event, including while its own generation job is awaiting
     * the event. Admission fences competing updates, never holds a monitor across Room I/O. */
    internal suspend fun commitTavernEvent(expectedIncarnation: Int, transform: (Conversation) -> Conversation?): Conversation? {
        val caller = currentCoroutineContext()
        val prepare = store.prepareWrite()
        return writeMutex.withLock {
            val (before, draft) = synchronized(this) {
                caller.ensureActive()
                if (!isInitialized || incarnation != expectedIncarnation || configDraftSaving) return@withLock null
                val before = state.value
                val proposed = transform(before) ?: return@withLock null
                if (proposed == before) return@withLock before
                val draft = prepare(proposed)
                require(draft.id == id)
                configDraftSaving = true
                before to draft
            }
            try {
                withContext(NonCancellable) {
                    val previous = lastWritten.takeIf { existsInDatabase }
                    var committed = false
                    fun publish() {
                        if (committed) return
                        synchronized(this@ConversationSession) {
                            check(state.value === before) { "Tavern event admission changed unexpectedly" }
                            _state.value = draft
                            lastWritten = draft
                            existsInDatabase = true
                            committed = true
                        }
                    }
                    store.writeTracked(previous, draft, ::publish)
                    publish()
                    draft
                }
            } finally {
                synchronized(this) { configDraftSaving = false }
            }
        }
    }

    /** History maintenance follows the same serialization as companion delivery. */
    internal suspend fun cleanupHistory(kind: me.rerere.rikkahub.data.model.HistoryCleanupKind): Int {
        val prepare = store.prepareWrite()
        return writeMutex.withLock {
            val (before, result) = synchronized(this) {
                check(canStartNextTurn && activeJobs.isEmpty() && submittingMessage == null &&
                    inbox.state.value.items.isEmpty()) { "请先停止生成、完成工具审批并清空待发送队列" }
                val before = state.value
                val result = before.cleanHistory(kind)
                if (result.removedParts > 0) {
                    update { result.conversation.copy(updateAt = Instant.now()) }
                }
                before to result
            }
            if (result.removedParts == 0) return@withLock 0
            withContext(NonCancellable) {
                try {
                    flushLocked(prepare)
                } catch (e: Exception) {
                    // Restore only versions this operation modified; concurrent edits win.
                    val old = before.messageNodes.flatMap { it.messages }.associateBy { it.id }
                    val cleaned = result.conversation.messageNodes.flatMap { it.messages }.associateBy { it.id }
                    update { latest ->
                        latest.copy(messageNodes = latest.messageNodes.map { node ->
                            node.copy(messages = node.messages.map { m ->
                                val prior = old[m.id]
                                if (prior != null && cleaned[m.id] == m) prior else m
                            })
                        })
                    }
                    try { flushLocked(prepare) } catch (restore: Exception) { e.addSuppressed(restore) }
                    throw e
                }
            }
            result.removedParts
        }
    }

    /** Background delivery shares deletion's write lock and never creates a missing conversation. */
    internal suspend fun appendCompanion(
        expected: Conversation,
        message: me.rerere.ai.ui.UIMessage,
        authorized: () -> Boolean,
    ): Conversation? = appendDirect(expected, message, authorized = { existsInDatabase && authorized() })

    internal suspend fun appendDirect(
        expected: Conversation,
        message: me.rerere.ai.ui.UIMessage,
        onCommitted: () -> Unit = {},
        authorized: () -> Boolean,
    ): Conversation? {
        val prepare = store.prepareWrite()
        return writeMutex.withLock {
            synchronized(this) {
                if (!isInitialized || !canStartNextTurn || submittingMessage != null ||
                    inbox.state.value.items.isNotEmpty() || duplexUnread.value.isNotEmpty() || state.value != expected || !authorized()
                ) return@withLock null
                update { it.upsertMessage(message.id, message).copy(updateAt = Instant.now(), chatSuggestions = emptyList()) }
            }
            withContext(NonCancellable) {
                var committed = false
                try {
                    flushLocked(prepare, onCommitted = {
                        committed = true
                        onCommitted()
                    })
                } catch (e: Exception) {
                    // A failed index or cleanup must not turn a later flush into a deletion.
                    // Leave lastWritten unchanged so the next flush retries derived work.
                    if (!committed) {
                        update { current -> current.copy(messageNodes = current.messageNodes.filterNot { it.id == message.id }) }
                    }
                    throw e
                }
            }
        }
    }

    internal suspend fun appendBackgroundMessage(
        taskId: Uuid,
        createdAt: String,
        text: String,
        authorized: () -> Boolean,
    ): Boolean {
        val prepare = store.prepareWrite()
        return writeMutex.withLock {
            synchronized(this) {
                if (!authorized() || state.value.isolatedStory) return@withLock false
                if (!isInitialized || !existsInDatabase || state.value.createAt.toEpochMilli().toString() != createdAt) {
                    return@withLock false
                }
                if (state.value.messageNodes.any { it.id == taskId }) return@withLock true
                if (!canStartNextTurn || inbox.state.value.items.isNotEmpty() || submittingMessage != null) {
                    return@withLock false
                }
                update { latest ->
                    latest.upsertMessage(
                        taskId, me.rerere.ai.ui.UIMessage.assistant(text).copy(id = taskId),
                    ).copy(updateAt = Instant.now())
                }
            }
            var committed = false
            try {
                flushLocked(prepare, onCommitted = { committed = true })
            } catch (e: Exception) {
                // A later ordinary flush must not publish an uncommitted background delivery.
                if (!committed) {
                    update { current -> current.copy(messageNodes = current.messageNodes.filterNot { it.id == taskId }) }
                }
                throw e
            }
            true
        }
    }

    /**
     * 只修改还没落库的新会话，只改内存，首次落库时一并写入；会话已经落库时不修改，返回 false。
     * 在 [flush] 的锁内判断，不会和首次落库交错
     */
    internal suspend fun updateDraft(transform: (Conversation) -> Conversation): Boolean {
        return writeMutex.withLock {
            if (existsInDatabase) return@withLock false
            update(transform)
            true
        }
    }

    /**
     * 只更新部分列的元数据：改内存，再按列落库，不重写消息节点。
     * 修改和落库都在 [flush] 的锁内进行，落库的先后与内存修改的先后一致。
     *
     * @param expectedIncarnation 跨挂起点的操作在开始时记下的 [incarnation]。[replace] 在同一把锁内递增它，
     * 所以在锁内比较才可靠：会话在这期间被删除或整条换掉时不写入，返回 false
     */
    internal suspend fun updateMetadata(
        transform: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
        expectedIncarnation: Int = incarnation,
        admit: (Conversation) -> Unit = {},
        afterCommit: suspend (Conversation) -> Unit = {},
    ): Boolean {
        val caller = currentCoroutineContext()
        return writeMutex.withLock {
            // Cancellation before admission is not a durable user intent. Once admitted,
            // the checked DB transaction and in-memory publication stay inseparable.
            caller.ensureActive()
            if (incarnation != expectedIncarnation) return@withLock false
            val (before, updated) = synchronized(this) {
                check(isInitialized) { "Conversation $id is not loaded yet" }
                val before = _state.value
                admit(before)
                before to transform(before).also { require(it.id == id) }
            }
            // Do not expose a rejected metadata edit. Preserve any history appended while
            // the single-column transaction is running.
            withContext(NonCancellable) {
                // Draft conversations already carry a bound config but have no database row.
                // Keep the edit in memory until the first insert; database existence is checked
                // under the same lock as flush(), so a concurrent first save cannot lose it.
                if (existsInDatabase) persist(updated)
                val published = update { latest -> if (latest === before) updated else transform(latest) }
                // Track the actual durable snapshot before any secondary settings write.
                // Concurrent history changes remain dirty and will be flushed separately.
                if (existsInDatabase && lastWritten === before) lastWritten = updated
                afterCommit(published)
            }
            caller.ensureActive()
            true
        }
    }

    /**
     * 整条替换会话（删除、撤销删除）：先停止并等待所有任务，在锁内改写数据库，再把内存换成与之一致的状态。
     * 页面和 SSE 仍然持有同一个会话对象，直接看到新状态，引用计数也不受影响。
     *
     * @param write 改写数据库；参数是替换前的内存状态，会话还没加载时为 null
     */
    internal suspend fun replace(
        conversation: Conversation,
        existsInDatabase: Boolean,
        write: suspend (previous: Conversation?) -> Unit,
    ) {
        require(conversation.id == id)
        cancelJobs().forEach { it.join() }
        // 正在进行的加载结束后才替换，否则加载结果会盖掉替换后的状态
        initializationMutex.withLock {
            writeMutex.withLock {
                write(state.value.takeIf { isInitialized })
                synchronized(this) {
                    _state.value = conversation
                    isInitialized = true
                    incarnation++
                    _pageOwner.value = Any()
                    duplexRunning = false
                    duplexUnread.value = emptySet()
                    duplexInputKnown.value = emptySet()
                }
                lastWritten = conversation
                this.existsInDatabase = existsInDatabase
            }
        }
        processingStatus.value = null
        replyMessageId.value = null
        generationStartedAt.value = null
    }

    // 失败和取消也必须保存已收到的内容，且保存完成前不能释放生成任务。
    suspend fun finishGeneration(epoch: Long? = null, replyId: Uuid? = null): Conversation = withContext(NonCancellable) {
        // Check inside the same synchronized transform as the state mutation. A
        // superseded job may flush current state but may not finish a successor's reasoning.
        tryUpdate { current ->
            if (epoch != null && generationNumber != epoch) null else current.copy(
                messageNodes = current.messageNodes.map { node ->
                    node.copy(messages = node.messages.map { message ->
                        if (epoch == null || message.id == replyId) message.finishReasoning() else message
                    })
                },
                updateAt = Instant.now(),
            )
        }
        flush()
    }

    // 从队列取出到写入会话历史之间，附件仍需作为有效引用保留。
    @Volatile
    var submittingMessage: QueuedMessage? = null
        internal set

    // 原子引用计数
    private val refCount = AtomicInteger(0)

    // 处理状态（如 OCR 识别中）
    val processingStatus = MutableStateFlow<String?>(null)

    // 最近一轮正在写的助手消息，这一轮还没有输出时为空。重新生成较早的消息时它不在会话末尾，
    // 生成期间那个节点还可能被切到别的分支，只能按 id 找
    val replyMessageId = MutableStateFlow<Uuid?>(null)

    // 最近一次生成任务开始的时间，用来认出这一轮报的错。在任务启动前同步记下，任务里报的错不会早于它
    val generationStartedAt = MutableStateFlow<Long?>(null)

    // 生成任务（内聚在 session 中）
    private val _generationJob = MutableStateFlow<Job?>(null)
    private var generationNumber = 0L
    private val activeJobs = mutableSetOf<Job>()
    val generationJob: StateFlow<Job?> = _generationJob.asStateFlow()
    val isGenerating: Boolean get() = _generationJob.value?.isActive == true

    // 任务槽里的任务在做什么；槽空着时是 null。界面靠它区分生成回复和压缩上下文
    private val _activity = MutableStateFlow<SessionActivity?>(null)
    val activity: StateFlow<SessionActivity?> = _activity.asStateFlow()

    /**
     * 能否自动开始下一轮（收件箱派发、自动压缩）：任务槽空着，且这一轮没有在等工具审批。
     * 压缩也占任务槽，所以压缩期间同样不会开始。
     */
    val canStartNextTurn: Boolean
        get() = !configDraftSaving && _generationJob.value == null && !state.value.isAwaitingToolApproval

    // 自动压缩已经为哪条回复试过；压缩失败后不再为同一条回复反复重试
    @Volatile
    var autoCompressedReplyId: Uuid? = null

    val isInUse: Boolean
        get() = refCount.get() > 0 || _generationJob.value != null ||
            inbox.state.value.items.isNotEmpty() || duplexUnread.value.isNotEmpty()

    // 空闲检查任务
    private var idleCheckJob: Job? = null

    internal fun acquire(): Int = refCount.incrementAndGet().also {
        cancelIdleCheck()
    }

    internal fun release(): Int = refCount.decrementAndGet().also {
        if (it <= 0) scheduleIdleCheck()
    }

    @Synchronized
    fun setJob(job: Job?, cancelPrevious: Boolean = true, activity: SessionActivity = SessionActivity.Generating) {
        if (job != null && configDraftSaving) {
            job.cancel()
            error("正在保存会话配置，请保存结束后再生成。")
        }
        val previous = _generationJob.value
        if (job != null) {
            generationNumber++
            generationStartedAt.value = System.currentTimeMillis()
        }
        // 先于任务槽更新，界面看到新任务时类型已经对了
        _activity.value = activity.takeIf { job != null }
        _generationJob.value = job
        if (cancelPrevious) previous?.cancel()
        if (job != null) activeJobs.add(job)
        job?.invokeOnCompletion { cause ->
            synchronized(this) {
                activeJobs.remove(job)
                // Also propagate cancellation when a queued coroutine never entered its body.
                if (!cancelPrevious && cause is CancellationException) previous?.cancel()
                // A replaced job must not clear or advance its successor.
                if (_generationJob.compareAndSet(job, null)) {
                    _activity.value = null
                    onGenerationFinished(id, cause)
                    if (refCount.get() <= 0) scheduleIdleCheck()
                }
            }
        }
        job?.start()
    }

    fun getJob(): Job? = _generationJob.value

    @Synchronized
    internal fun generationEpoch(): Long = generationNumber

    @Synchronized
    internal fun ownsGeneration(epoch: Long): Boolean = generationNumber == epoch

    internal suspend fun stopGeneration() {
        val (number, version, jobs) = synchronized(this) {
            inbox.pause()
            duplexUnread.value = emptySet()
            Triple(generationNumber, incarnation, cancelJobs())
        }
        if (jobs.isEmpty()) return
        jobs.forEach { it.join() }
        // A successor can even finish while the old job unwinds, leaving the slot empty again.
        synchronized(this) {
            if (!isInitialized || version != incarnation || number != generationNumber) return
            tryUpdate { it.cancelInterruptedTools(replyMessageId.value) }
        }
        flush()
    }

    /** 占着任务槽的任务中途换了在做的事（生成回复的中途压缩上下文）；槽空着时不改 */
    @Synchronized
    fun setActivity(activity: SessionActivity) {
        if (_generationJob.value != null) _activity.value = activity
    }

    @Synchronized
    fun cancelJobs(): List<Job> = activeJobs.toList().also { jobs ->
        // Cancel waiters first so a predecessor finishing cannot start the next approval.
        jobs.asReversed().forEach { it.cancel() }
    }

    private fun scheduleIdleCheck() {
        idleCheckJob?.cancel()
        idleCheckJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            if (refCount.get() <= 0 && !isGenerating) {
                // 回收前把只改了内存的内容落库；落库失败就留在内存里，等下次释放引用或生成结束时再检查。
                // 还没落过库的会话不在这里新建：只打开过、没发过消息的新会话不该留下记录
                try {
                    if (existsInDatabase) flush()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, chatDiagnostic("Failed to persist conversation before eviction", e))
                    return@launch
                }
                onIdle(id)
            }
        }
    }

    private fun cancelIdleCheck() {
        idleCheckJob?.cancel()
        idleCheckJob = null
    }

    @Synchronized
    fun cleanup() {
        _generationJob.value = null
        cancelJobs()
        idleCheckJob?.cancel()
        idleCheckJob = null
    }
}

/** Serialize approval saves without cancelling earlier decisions; stopping cancels the whole chain. */
/** 会话任务槽里的任务类型 */
enum class SessionActivity {
    /** 生成回复：发送、重新生成、审批后继续 */
    Generating,

    /** 压缩上下文：手动或自动 */
    Compressing,
}

internal suspend fun afterPreviousGeneration(previous: Job?, block: suspend () -> Unit) {
    try {
        previous?.join()
        block()
    } catch (e: CancellationException) {
        previous?.cancel()
        withContext(NonCancellable) { previous?.join() }
        throw e
    }
}
