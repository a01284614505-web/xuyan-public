package me.rerere.rikkahub.service.companion

import android.content.Context
import android.util.AtomicFile
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.LocalMemoryRecall
import me.rerere.rikkahub.data.ai.tools.safeMemoryText
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.memoryEvidenceHash
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.service.ChatService
import org.koin.core.context.GlobalContext
import java.io.File
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

internal fun todayStart() = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

@Serializable
internal data class Evidence(
    val message: String,
    val time: String,
    val user: Boolean,
    val quote: String,
    val category: String,
    val hash: String,
    val origin: String? = null,
)

@Serializable
internal data class Digest(
    val id: String,
    val created: Long,
    val updated: Long,
    val coverage: List<String>,
    val entries: List<Evidence>,
    val related: List<String> = emptyList(),
    val isolated: Boolean = false,
    val owner: String = "",
    val changed: Long = 0,
) {
    val important get() = changed >= todayStart()
    val topics get() = entries.filter { it.user }.takeLast(3).joinToString(" ") { it.quote }
    fun excerpt() = entries.joinToString("\n") {
        "${it.origin ?: id}/${it.message} ${it.time} ${if (it.user) "用户" else "助手"} ${it.category} ${it.quote}"
    }
}

private val categories = listOf(
    "决定" to Regex("决定|确定|就这么|选定|采用|decided|agreed", RegexOption.IGNORE_CASE),
    "待办" to Regex("待办|还没|尚未|需要|计划|打算|todo|pending|need to", RegexOption.IGNORE_CASE),
    "进展" to Regex("已完成|做好|解决了|完成了|进度|提交了|finished|done|shipped", RegexOption.IGNORE_CASE),
    "跟进" to Regex("[?？]|下次|之后|回头|明天|稍后|follow up|later", RegexOption.IGNORE_CASE),
    "事实" to Regex("我是|我在|喜欢|我的|不想|偏好|I am|my |prefer", RegexOption.IGNORE_CASE),
)

private fun UIMessage.signature() = memoryEvidenceHash("$id/$role/$createdAt/$isContextCheckpoint/${toText()}")

/** Local extractive index. Never infer a user fact from assistant prose. */
internal fun revise(c: Conversation, prior: Digest?, now: Long, previous: Conversation? = null): Digest {
    val messages = c.currentMessages
    val old = prior?.takeIf {
        it.created == c.createAt.toEpochMilli() && it.isolated == c.isolatedStory && it.owner == c.assistantId.toString()
    }
    // Same immutable UIMessage instance means the covered text and branch did not change.
    val keys = messages.mapIndexed { i, message ->
        if (old != null && previous?.messageNodes?.getOrNull(i)?.currentMessage === message) {
            old.coverage.getOrNull(i) ?: message.signature()
        } else message.signature()
    }
    if (old != null && old.coverage == keys) return old
    val prefix = old?.coverage?.let { previous ->
        (0 until minOf(previous.size, keys.size)).firstOrNull { keys[it] != previous[it] }
            ?: minOf(previous.size, keys.size)
    } ?: 0
    // A destructive edit can uncover older entries previously outside the retained window.
    val append = old != null && prefix == old.coverage.size
    val entries = if (append) checkNotNull(old).entries.toMutableList() else mutableListOf()
    for (i in (if (append) prefix else 0) until messages.size) {
        val m = messages[i]
        if (m.isSynthetic || m.isContextCheckpoint || m.role !in setOf(MessageRole.USER, MessageRole.ASSISTANT)) continue
        val body = safeMemoryText(m.toText()).trim()
        if (body.isEmpty()) continue
        val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(100).toList()
        val highlights = categories.mapNotNull { (category, pattern) ->
            lines.firstOrNull { pattern.containsMatchIn(it) }?.let { category to it }
        }.distinctBy { it.second }
        for ((category, quote) in highlights.ifEmpty { listOf("主题" to body) }) {
            entries += Evidence(m.id.toString(), m.createdAt.toString(), m.role == MessageRole.USER, quote.take(180), category, keys[i])
        }
    }
    val retained = entries.asReversed().groupBy { it.category to it.user }.values.flatMap { it.take(4) }.toSet()
    val significant = entries.any { it.category in setOf("决定", "进展", "待办") && it !in old?.entries.orEmpty() }
    return Digest(
        c.id.toString(), c.createAt.toEpochMilli(), now, keys, entries.filter { it in retained },
        isolated = c.isolatedStory, owner = c.assistantId.toString(),
        changed = if (significant) c.updateAt.toEpochMilli() else old?.changed ?: 0,
    )
}

/** Use the same policy at selection and immediately before sending/committing. */
internal fun canShareDigest(
    targetConversation: Conversation, target: Assistant,
    sourceConversation: Conversation, source: Assistant,
): Boolean =
    targetConversation.isOrdinaryCompanionConversation() && sourceConversation.isOrdinaryCompanionConversation() &&
        !target.rp.enabled && !source.rp.enabled &&
        target.id == targetConversation.assistantId && source.id == sourceConversation.assistantId &&
        target.enableMemory && target.enableRecentChatsReference &&
        source.enableMemory && source.enableRecentChatsReference && source.memoryId == target.memoryId &&
        (source.id == target.id || (source.useGlobalMemory && target.useGlobalMemory))

internal class DigestIndex(private val context: Context) {
    private val prefs = context.getSharedPreferences("companion-index", Context.MODE_PRIVATE)
    private fun file(id: String) = AtomicFile(File(context.noBackupFilesDir, "digests/${Uuid.parse(id)}"))
    private val work get() = WorkManager.getInstance(context)
    private val repo get() = GlobalContext.get().get<ConversationRepository>()
    // Active sessions can have edits that have not reached Room yet. Do not authorize
    // a stale source/version from the database during this window.
    private suspend fun liveConversation(id: String): Conversation? =
        GlobalContext.get().get<ChatService>().getConversation(Uuid.parse(id))

    fun written(c: Conversation): Unit = synchronized(live) {
        live[c.id.toString()] = WeakReference(c)
        if (live.size > 12) live.remove(live.keys.first())
    }

    fun opened(id: Uuid) {
        prefs.edit().putLong("open:$id", System.currentTimeMillis()).apply()
    }

    fun queue(id: Uuid, delaySeconds: Long, trigger: String) {
        val request = OneTimeWorkRequestBuilder<DigestWorker>()
            .setInputData(workDataOf("id" to id.toString(), "trigger" to trigger))
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()
        val name = if (trigger == "空闲") "digest-idle-$id" else "digest-$id"
        work.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
    }

    suspend fun forget(id: Uuid) = lock.withLock {
        work.cancelUniqueWork("digest-$id")
        work.cancelUniqueWork("digest-idle-$id")
        synchronized(live) { live.remove(id.toString()) }
        covered.remove(id.toString())
        file(id.toString()).delete()
        prefs.edit().remove("open:$id").remove("change:$id").remove("important:$id").apply()
    }

    fun recent(since: Long = 0): List<String> = prefs.all.entries
        .filter { (it.key.startsWith("open:") || it.key.startsWith("change:")) && (it.value as Long) >= since }
        .sortedByDescending { it.value as Long }.map { it.key.substringAfter(':') }.distinct()

    private fun read(id: String): Digest? = runCatching {
        codec.decodeFromString<Digest>(file(id).readFully().decodeToString())
    }.getOrNull()

    suspend fun refresh(id: String, trigger: String) {
        val events = lock.withLock {
            val cached = synchronized(live) { live[id]?.get() }
            val c = cached?.takeUnless { trigger == "每日" } ?: repo.getConversationById(Uuid.parse(id)) ?: return@withLock emptyList<CompanionEvent>()
            val previous = covered[id]
            if (previous?.second?.get() === c) return@withLock emptyList<CompanionEvent>()
            val old = read(id)
            val unchanged = previous?.takeIf { it.first == old?.updated }?.second?.get()
            val next = revise(c, old, System.currentTimeMillis(), unchanged)
            if (next === old) return@withLock emptyList<CompanionEvent>()
            val links = if (!next.isolated && ProactiveScheduler.options.value.share) {
                val koin = GlobalContext.get()
                val settings = koin.get<SettingsStore>().awaitLoaded()
                retrieve(c, settings, koin.get(), true, next)?.related.orEmpty()
            } else emptyList()
            val out = file(id)
            val stream = out.startWrite()
            try {
                stream.write(codec.encodeToString(next.copy(related = links)).encodeToByteArray())
                out.finishWrite(stream)
            } catch (e: Exception) {
                out.failWrite(stream)
                throw e
            }
            covered[id] = next.updated to WeakReference(c)
            if (covered.size > 12) covered.remove(covered.keys.first())
            prefs.edit().putLong("change:$id", c.updateAt.toEpochMilli())
                .putString("status", "$trigger · 已整理 ${next.coverage.size} 条").apply()
            digestEvents(c, old, next, ProactiveScheduler.options.value, System.currentTimeMillis())
        }
        // Never enter the scheduler while holding the digest index lock.
        if (events.isNotEmpty()) ProactiveScheduler.offerDigestEvents(events)
    }

    fun status() = prefs.getString("status", "等待整理").orEmpty()
    fun failed() = prefs.edit().putString("status", "整理失败，等待重试").apply()

    suspend fun current(id: String): Digest? {
        val c = repo.getConversationById(Uuid.parse(id)) ?: return null
        val local = read(id)?.takeIf { it.matches(c) } ?: return null
        if (local.isolated || !ProactiveScheduler.options.value.share) return local.copy(related = emptyList())
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsStore>().awaitLoaded()
        val related = retrieve(c, settings, koin.get(), true, local)?.related.orEmpty()
        return local.copy(related = related)
    }

    private fun Digest.matches(c: Conversation) = created == c.createAt.toEpochMilli() &&
        isolated == c.isolatedStory && owner == c.assistantId.toString() &&
        coverage == c.currentMessages.map { it.signature() }

    /** Only verified user quotes may leave a conversation. Recheck live permissions before each request and append. */
    suspend fun permitted(c: Conversation, settings: Settings, graph: MemoryGraphRepository, snapshot: Digest?): Boolean {
        val evidence = snapshot?.entries.orEmpty().filter { it.origin != null }
        if (evidence.isEmpty()) return true
        val target = settings.getAssistantOf(c)
        if (!ProactiveScheduler.options.value.share ||
            !graph.isAuthorized(target.memoryId, target.id)
        ) return false
        return evidence.groupBy { checkNotNull(it.origin) }.all { (id, quotes) ->
            val other = liveConversation(id) ?: return@all false
            val source = settings.getAssistantOf(other)
            if (!canShareDigest(c, target, other, source) ||
                !graph.isAuthorized(source.memoryId, source.id)
            ) return@all false
            val active = other.currentMessages.associateBy { it.id.toString() }
            quotes.all {
                it.user && active[it.message]?.signature() == it.hash &&
                    graph.isSourceAvailable(target.memoryId, MemorySource(id, it.message), target.id)
            } && liveConversation(id) == other
        }
    }

    /** A local-only recovery pass. Never calls a model, never restores events from before binding. */
    suspend fun recoverRecentEvents(config: CompanionOptions, now: Long): List<CompanionEvent> {
        if (!config.active || !config.eventDriven || !config.share) return emptyList()
        return recent(config.eventModeSince).take(20).flatMap { id ->
            val snapshot = read(id) ?: return@flatMap emptyList()
            val current = liveConversation(id) ?: return@flatMap emptyList()
            if (!snapshot.matches(current)) return@flatMap emptyList()
            digestEvents(current, null, snapshot, config, now)
        }
    }

    /** Re-read every pending event from the current selected user-message version. */
    suspend fun retrieveEvents(
        c: Conversation, settings: Settings, graph: MemoryGraphRepository,
        config: CompanionOptions, events: List<CompanionEvent>,
    ): Digest? {
        if (!config.matchesDedicated(c) || !config.share) return null
        val target = settings.getAssistantOf(c)
        if (target.rp.enabled || !graph.isAuthorized(target.memoryId, target.id)) return null
        val verified = mutableListOf<Evidence>()
        for (event in events) {
            val sourceConversation = liveConversation(event.source) ?: continue
            val source = settings.getAssistantOf(sourceConversation)
            if (!canShareDigest(c, target, sourceConversation, source) ||
                !graph.isAuthorized(source.memoryId, source.id)) continue
            val message = sourceConversation.currentMessages.firstOrNull { it.id.toString() == event.message &&
                it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint && !it.proactive } ?: continue
            if (message.signature() != event.hash) continue
            val snapshot = read(event.source) ?: continue
            if (snapshot.created != sourceConversation.createAt.toEpochMilli() || snapshot.owner != sourceConversation.assistantId.toString()) continue
            val quotes = snapshot.entries.filter { it.user && it.message == event.message && it.hash == event.hash }
            if (quotes.isEmpty() || !graph.isSourceAvailable(target.memoryId, MemorySource(event.source, event.message), target.id) ||
                liveConversation(event.source) != sourceConversation) continue
            verified += quotes.take(2).map { it.copy(origin = event.source) }
        }
        if (verified.isEmpty()) return null
        return Digest(c.id.toString(), c.createAt.toEpochMilli(), System.currentTimeMillis(),
            c.currentMessages.map { it.signature() }, verified, related = verified.mapNotNull { it.origin }.distinct(),
            isolated = false, owner = c.assistantId.toString())
    }

    suspend fun retrieve(
        c: Conversation,
        settings: Settings,
        graph: MemoryGraphRepository,
        share: Boolean,
        revised: Digest? = null,
    ): Digest? {
        val target = settings.getAssistantOf(c)
        val own = (revised ?: read(c.id.toString())?.takeIf { it.matches(c) })?.copy(related = emptyList()) ?: return null
        if (c.isolatedStory || !share || target.id != c.assistantId ||
            !target.enableMemory || !target.enableRecentChatsReference ||
            !graph.isAuthorized(target.memoryId, target.id)
        ) return own
        val owners = settings.assistants.filter {
            it.enableMemory && it.enableRecentChatsReference && it.memoryId == target.memoryId
        }.mapTo(mutableSetOf()) { it.id.toString() }
        val candidates = recent().filterNot { it == own.id }.take(40).mapNotNull { read(it) }
            .filter { !it.isolated && it.owner in owners }
        val docs = candidates.map { LocalMemoryRecall.Document(it.id, it.topics, emptyList()) }
        val hits = LocalMemoryRecall.search(docs, own.topics, 5).hits.map { it.document.path }
        val today = recent(todayStart()).toSet()
        val activeToday = candidates.filter { it.id in today }.sortedByDescending { it.important }.map { it.id }
        val ranked = (activeToday.take(1) + hits + activeToday).distinct()
        val result = mutableListOf<Evidence>()
        val related = mutableListOf<String>()
        for (id in ranked.take(8)) {
            val other = liveConversation(id) ?: continue
            val source = settings.getAssistantOf(other)
            if (!canShareDigest(c, target, other, source) || !graph.isAuthorized(source.memoryId, source.id)) continue
            val digest = candidates.first { it.id == id }
            if (digest.created != other.createAt.toEpochMilli() || digest.owner != other.assistantId.toString()) continue
            val active = other.currentMessages.associateBy { it.id.toString() }
            val quotes = digest.entries.filter { it.user }.sortedBy {
                it.category in setOf("待办", "跟进", "决定")
            }.takeLast(4).filter {
                active[it.message]?.signature() == it.hash &&
                    graph.isSourceAvailable(target.memoryId, MemorySource(id, it.message), target.id)
            }
            if (quotes.isEmpty() || liveConversation(id) != other) continue
            related += id
            result += quotes.map { it.copy(origin = id) }
            if (related.size == 3) break
        }
        return own.copy(entries = own.entries.takeLast(10) + result, related = related)
    }

    companion object {
        private val lock = Mutex()
        private val live = linkedMapOf<String, WeakReference<Conversation>>()
        private val covered = linkedMapOf<String, Pair<Long, WeakReference<Conversation>>>()
    }
}

class DigestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val index = DigestIndex(applicationContext)
        try {
            val id = inputData.getString("id")
            if (id == null) {
                val repo = GlobalContext.get().get<ConversationRepository>()
                repo.updatedSince(System.currentTimeMillis() - 2 * 86400000L).forEach { index.refresh(it, "每日") }
            } else index.refresh(id, inputData.getString("trigger").orEmpty())
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            index.failed()
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
