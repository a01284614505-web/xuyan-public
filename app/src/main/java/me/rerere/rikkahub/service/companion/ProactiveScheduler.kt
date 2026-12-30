package me.rerere.rikkahub.service.companion

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.data.model.memoryEvidenceHash
import me.rerere.rikkahub.service.ChatNotificationManager
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.background.BackgroundStatus
import me.rerere.rikkahub.service.background.BackgroundTasks
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

@Serializable
internal data class Contact(val id: String, val time: Long, val user: String, val topic: String)

@Serializable
internal data class Activity(val time: Long, val status: String, val detail: String = "")

@Serializable
internal data class Ledger(
    val planned: Long = 0,
    val lastTarget: String? = null,
    val checked: Long = 0,
    val contacts: List<Contact> = emptyList(),
    val history: List<Activity> = emptyList(),
    val pendingEvents: List<CompanionEvent> = emptyList(),
    val seenEvents: List<SeenEvent> = emptyList(),
    val eventChecked: Long = 0,
)

internal object ProactiveScheduler {
    private const val JOB = "proactive-check"
    private const val EVENT_JOB = "proactive-event"
    private val gate = Mutex()
    private lateinit var context: Context
    private val store get() = context.getSharedPreferences("proactive", Context.MODE_PRIVATE)
    private val work get() = WorkManager.getInstance(context)
    private val koin get() = GlobalContext.get()
    private val chat get() = koin.get<ChatService>()
    val options = MutableStateFlow(CompanionOptions())
    val ledger = MutableStateFlow(Ledger())
    @Volatile private var running: Job? = null
    @Volatile private var foreground = false
    @Volatile private var lastInput = 0L
    @Volatile private var lastTargetInput = 0L

    fun start(app: Context, scope: AppScope) {
        context = app.applicationContext
        options.value = runCatching {
            codec.decodeFromString<CompanionOptions>(store.getString("options", null) ?: "{}")
        }.getOrDefault(CompanionOptions())
        // Upgrades must not keep sending unsolicited messages to random old windows.
        if (options.value.enabled && !options.value.eventDriven) {
            options.value = options.value.copy(enabled = false)
            store.edit().putString("options", codec.encodeToString(options.value)).apply()
        }
        ledger.value = runCatching {
            codec.decodeFromString<Ledger>(store.getString("ledger", null) ?: "{}")
        }.getOrElse {
            options.value = options.value.copy(enabled = false)
            Ledger()
        }
        lastInput = store.getLong("input", System.currentTimeMillis())
        lastTargetInput = store.getLong("target-input", 0L)
        if (!store.contains("input")) store.edit().putLong("input", lastInput).apply()
        if (ledger.value.history.lastOrNull()?.status in listOf("正在分析", "正在生成消息", "正在发送")) {
            record("已取消", "进程重启，未投递部分已放弃")
        }
        work.enqueueUniquePeriodicWork(
            "daily-digests", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DigestWorker>(1, TimeUnit.DAYS).build(),
        )
        schedule()
        scope.launch(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                foreground = true
                try {
                    while (isActive) {
                        delay(60_000)
                        val config = options.value
                        if (config.active && (!config.eventDriven || config.eventPeriodicCheck)) tick()
                    }
                } finally {
                    foreground = false
                }
            }
        }
    }

    private fun schedule() {
        if (options.value.active && (!options.value.eventDriven || options.value.eventPeriodicCheck)) {
            work.enqueueUniquePeriodicWork(
                JOB, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CompanionWorker>(15, TimeUnit.MINUTES).build(),
            )
        } else work.cancelUniqueWork(JOB)
        if (options.value.active && options.value.eventDriven) scheduleEventWake()
        else work.cancelAllWorkByTag(EVENT_JOB)
    }

    @Synchronized
    fun configure(value: CompanionOptions) {
        running?.cancel()
        val old = options.value
        val newBinding = value.eventDriven && (!old.eventDriven || old.dedicatedConversationId != value.dedicatedConversationId ||
            old.dedicatedAssistantId != value.dedicatedAssistantId || !old.enabled && value.enabled || !old.share && value.share)
        val next = if (newBinding || value.eventDriven && value.eventModeSince <= 0) {
            value.copy(eventModeSince = System.currentTimeMillis())
        } else value.copy(eventModeSince = old.eventModeSince)
        options.value = next
        store.edit().putString("options", codec.encodeToString(next)).apply()
        if (newBinding) {
            lastTargetInput = 0L
            store.edit().remove("target-input").apply()
        }
        if (newBinding || !next.enabled || !next.eventDriven || !next.share) {
            save(ledger.value.copy(pendingEvents = emptyList(), eventChecked = 0, planned = 0), durable = true)
        }
        schedule()
    }

    fun navigation() {
        // Entering/leaving a page is not a new user message in dedicated mode.
        if (!options.value.eventDriven) input()
    }

    @Synchronized
    fun offerDigestEvents(events: List<CompanionEvent>) {
        if (!::context.isInitialized) return
        val config = options.value
        if (!config.active || !config.eventDriven || !config.share) return
        val now = System.currentTimeMillis()
        val pending = mergePendingEvents(ledger.value.pendingEvents, ledger.value.seenEvents,
            events.filter { it.observed >= config.eventModeSince }, now)
        if (pending == ledger.value.pendingEvents) return
        save(ledger.value.copy(pendingEvents = pending), durable = true)
        scheduleEventWake()
    }

    private fun scheduleEventWake(notBefore: Long = 0) {
        val config = options.value
        val state = ledger.value
        if (!config.active || !config.eventDriven || state.pendingEvents.isEmpty()) return
        val now = System.currentTimeMillis()
        // Unique minute buckets prevent a burst of events from creating duplicate workers.
        val due = maxOf(notBefore, config.eventDue(now, state.eventChecked, lastInput, lastTargetInput))
        val request = OneTimeWorkRequestBuilder<CompanionWorker>()
            .setInitialDelay((due - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .addTag(EVENT_JOB).build()
        work.enqueueUniqueWork("$EVENT_JOB-${due / 60000L}", ExistingWorkPolicy.KEEP, request)
    }

    fun typing(conversationId: Uuid? = null) {
        val config = options.value
        val target = config.eventDriven && conversationId != null && conversationId.toString() == config.dedicatedConversationId
        val last = if (target) lastTargetInput else lastInput
        if (running != null && config.cancelsForInput(conversationId?.toString()) || System.currentTimeMillis() - last >= 5000) {
            input(conversationId)
        }
    }

    fun input(conversationId: Uuid? = null) {
        if (!::context.isInitialized) return
        val config = options.value
        val now = System.currentTimeMillis()
        lastInput = now
        val editor = store.edit().putLong("input", now)
        if (config.eventDriven && conversationId != null && conversationId.toString() == config.dedicatedConversationId) {
            lastTargetInput = now
            editor.putLong("target-input", now)
        }
        if (config.cancelsForInput(conversationId?.toString())) running?.cancel()
        editor.apply()
    }

    @Synchronized
    private fun save(next: Ledger, durable: Boolean = false) {
        val editor = store.edit().putString("ledger", codec.encodeToString(next))
        if (durable) check(editor.commit()) else editor.apply()
        ledger.value = next
    }

    @Synchronized
    private fun record(status: String, detail: String = "") {
        val old = ledger.value
        val summary = detail.take(120)
        if (old.history.lastOrNull()?.let { it.status == status && it.detail == summary } == true) return
        save(old.copy(history = (old.history + Activity(System.currentTimeMillis(), status, summary)).takeLast(80)))
    }

    @Synchronized
    private fun updateLedger(durable: Boolean = false, update: (Ledger) -> Ledger) = save(update(ledger.value), durable)

    suspend fun tick() = withContext(Dispatchers.IO) {
        if (!::context.isInitialized || !gate.tryLock()) return@withContext
        try {
            coroutineScope {
                running = currentCoroutineContext().job
                withTimeoutOrNull(180_000) { evaluate() } ?: record("执行失败", "请求超时")
            }
        } catch (e: CancellationException) {
            record("已取消")
            currentCoroutineContext().ensureActive()
        } catch (_: PlannerParseException) {
            record("计划解析失败", "模型未返回有效 JSON 发言计划")
        } catch (_: PlannerRequestException) {
            record("模型请求失败", "检查判断模型、网络或额度")
        } catch (_: EventEvidenceUnavailableException) {
            record("规则拒绝", "来源已失效或跨会话记忆未授权")
        } catch (_: InvalidatedPlanException) {
            record("已取消", "会话或授权发生变化")
        } catch (_: Exception) {
            record("执行失败", "请检查模型、网络、会话及授权")
        } finally {
            running = null
            gate.unlock()
            if (options.value.eventDriven) scheduleEventWake(System.currentTimeMillis() + 60_000)
        }
    }

    private suspend fun priorTasks(activeOnly: Boolean = false): Boolean {
        val state = BackgroundTasks.get(context).state.first()
        val now = System.currentTimeMillis()
        return state.storageError || state.tasks.any {
            it.status in setOf(BackgroundStatus.RUNNING, BackgroundStatus.COMMITTING) ||
                (it.status == BackgroundStatus.QUEUED && it.dueAt in (now - 60000)..(now + 180000))
        } || (!activeOnly && state.attemptsAt.any { now - it < 3600000 })
    }

    private fun Conversation.userKey() = currentMessages.lastOrNull {
        it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint
    }?.id?.toString()

    private suspend fun evaluate() {
        val config = options.value
        if (!config.active) return
        if (config.eventDriven) return evaluateEvents(config)
        if (chat.companionBusy()) return record("等待条件", "会话正在处理消息")
        val now = System.currentTimeMillis()
        val old = ledger.value
        val times = old.contacts.map { it.time }.filter { now - it < 86400000 }
        val activity = lastInput
        val due = config.due(now, old.checked, activity, times)
        if (due > now) {
            if (old.planned != due) updateLedger { it.copy(planned = due) }
            return record("等待条件", "尚未达到空闲、间隔、免打扰或联系频率条件")
        }
        if (priorTasks()) return record("等待条件", "其他后台任务正在运行或冷却")
        val index = DigestIndex(context)
        val candidates = index.recent().take(10)
        // Retry a silent conversation only after giving other active conversations a turn.
        val ordered = candidates.sortedBy { if (it == old.lastTarget) 1 else 0 }
        val c = ordered.firstNotNullOfOrNull { id ->
            chat.getConversation(Uuid.parse(id))?.takeIf { candidate ->
                val key = candidate.userKey()
                key != null && !candidate.isAwaitingToolApproval &&
                    (!candidate.isolatedStory || candidate.config?.rp?.enabled == true) &&
                    candidate.currentMessages.lastOrNull()?.role == MessageRole.ASSISTANT &&
                    now - candidate.updateAt.toEpochMilli() >= config.idle * 60000L &&
                    old.contacts.none { it.id == id && it.user == key && now - it.time < 86400000L }
            }
        } ?: return record("等待条件", "没有达到条件的会话")
        val id = c.id.toString()
        val settings = koin.get<SettingsStore>().awaitLoaded()
        val planner = ProactivePlanner(c, settings, config, index)
        fun authorized() = config == options.value && config.windowOpen(now, System.currentTimeMillis()) &&
            activity == lastInput &&
            settings == koin.get<SettingsStore>().settingsFlow.value && !chat.companionBusy()
        currentCoroutineContext().ensureActive()
        if (!authorized()) return
        updateLedger(durable = true) { it.copy(checked = now, lastTarget = id, planned = config.due(now, now, activity, times)) }
        record("正在分析")
        if (!authorized()) return record("已取消")
        val plan = planner.decide(activity, old.contacts.filter { it.id == id })
        if (!authorized() || !planner.valid()) return record("已取消")
        val topic = plan.topic.trim().take(100)
        val key = memoryEvidenceHash(topic.lowercase().filter { it.isLetterOrDigit() })
        if (!plan.speak) return record("模型决定沉默", plan.reason)
        plan.rejection(config, id)?.let { return record("规则拒绝", it) }
        if (old.contacts.any { now - it.time < 86400000 &&
            memoryEvidenceHash(it.topic.lowercase().filter { ch -> ch.isLetterOrDigit() }) == key }) {
            return record("话题重复", "24小时内已经主动联系过相同主题")
        }
        if (!authorized() || !planner.valid()) return record("已取消")
        record("正在生成消息", plan.reason)
        val messages = planner.compose(plan)
        if (messages.isEmpty()) return record("模型决定沉默", "生成模型没有返回可发送正文")
        val sentAt = System.currentTimeMillis()
        if (!authorized() || !planner.valid() || priorTasks() ||
            config.due(sentAt, old.checked, activity, times) > sentAt
        ) return record("已取消")
        val reservation = Contact(id, sentAt, checkNotNull(c.userKey()), topic)
        val batch = Uuid.random()
        var expected: Conversation = c
        for ((i, text) in messages.withIndex()) {
            if (i > 0) delay(planner.delivery.delayMs())
            val job = currentCoroutineContext().job
            if (!planner.valid(expected) || priorTasks()) return record("已取消")
            val message = UIMessage.assistant(text).copy(
                modelId = if (plan.generate || plan.recall) planner.writer.id else planner.decisionModel.id,
                proactive = true,
                id = if (i == 0) batch else Uuid.random(),
                sequenceId = batch.takeIf { messages.size > 1 },
            )
            expected = appendWithReservation(
                first = i == 0,
                reserve = {
                    updateLedger(durable = true) { current ->
                        current.copy(
                            contacts = current.contacts.filter { sentAt - it.time < 86400000 } + reservation,
                            planned = config.due(sentAt, now, activity, times + sentAt),
                        )
                    }
                    record("正在发送", topic)
                },
                release = {
                    updateLedger(durable = true) { current ->
                        current.copy(
                            contacts = current.contacts.filterNot { it === reservation },
                            planned = if (config == options.value) config.due(now, now, activity, times) else current.planned,
                        )
                    }
                },
            ) {
                chat.appendCompanion(expected, message) {
                    val current = System.currentTimeMillis()
                    job.isActive && authorized() && config.due(current, old.checked, activity, times) <= current
                }
            } ?: return record("已取消", "会话发生变化")
        }
        record("已完成", topic)
        if (config.notifyUser && authorized() && !foreground && NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            runCatching { koin.get<ChatNotificationManager>().companionNotification(c.id) }
        }
    }
    @Synchronized
    private fun invalidateDedicated(reason: String) {
        // A deleted/rebound/RP target may never redirect. Disable until user explicitly enables/binds again.
        options.value = options.value.copy(enabled = false)
        store.edit().putString("options", codec.encodeToString(options.value)).apply()
        save(ledger.value.copy(pendingEvents = emptyList(), planned = 0), durable = true)
        record("规则拒绝", reason)
    }

    /** One batch, once. No planner call without new, verified source events. */
    private suspend fun evaluateEvents(config: CompanionOptions) {
        if (!config.share) return record("规则拒绝", "跨会话共享未开启")
        val now = System.currentTimeMillis()
        if (config.eventPeriodicCheck && ledger.value.pendingEvents.isEmpty()) {
            // Recover a committed digest after a process death between its write and event enqueue.
            offerDigestEvents(DigestIndex(context).recoverRecentEvents(config, now))
        }
        val state = ledger.value
        val pending = mergePendingEvents(state.pendingEvents, state.seenEvents, emptyList(), now)
        if (pending != state.pendingEvents) {
            updateLedger(durable = true) { it.copy(pendingEvents = mergePendingEvents(it.pendingEvents, it.seenEvents, emptyList(), now)) }
            record("已跳过", "过期或重复事件已移除")
        }
        if (pending.isEmpty()) {
            updateLedger { it.copy(planned = 0) }
            return record("等待事件", "没有新的已提交用户事实或进展")
        }
        val targetId = runCatching { Uuid.parse(checkNotNull(config.dedicatedConversationId)) }.getOrNull()
            ?: return invalidateDedicated("未配置有效专属会话")
        val c: Conversation = chat.getConversation(targetId)
            ?: return invalidateDedicated("专属会话已删除或变更，请重新绑定")
        if (!config.matchesDedicated(c)) {
            return invalidateDedicated("专属会话已删除或变更，请重新绑定")
        }
        val settings = koin.get<SettingsStore>().awaitLoaded()
        val assistant = settings.getAssistantOf(c)
        if (assistant.id != c.assistantId || assistant.rp.enabled) {
            return invalidateDedicated("专属助手不存在或已变更为 RP")
        }
        if (!assistant.enableMemory || !assistant.enableRecentChatsReference) {
            return invalidateDedicated("专属助手未授权跨会话记忆")
        }
        val activity = lastInput
        val targetActivity = lastTargetInput
        val due = config.eventDue(now, state.eventChecked, activity, targetActivity)
        if (due > now) {
            if (state.planned != due) updateLedger { it.copy(planned = due) }
            return record("等待条件", "等待空闲、事件冷却或免打扰结束")
        }
        if (chat.companionBusy(targetId) || priorTasks(activeOnly = true)) {
            return record("等待条件", "专属会话或后台任务正在处理")
        }
        val events = pending.take(3)
        val planner = ProactivePlanner(c, settings, config, DigestIndex(context), events)
        fun authorized() = config == options.value && config.windowOpen(now, System.currentTimeMillis()) &&
            config.eventActivityStillValid(activity, lastInput, targetActivity, lastTargetInput) &&
            planner.settingsStillValid(koin.get<SettingsStore>().settingsFlow.value) && !chat.companionBusy(targetId)
        currentCoroutineContext().ensureActive()
        if (!authorized()) return record("已取消")
        // Consume before the first model call. No crash/retry can spend or deliver twice.
        val reserved = synchronized(this) {
            if (options.value != config || !config.eventActivityStillValid(activity, lastInput, targetActivity, lastTargetInput) ||
                !ledger.value.pendingEvents.map { it.id }.containsAll(events.map { it.id })) false
            else {
                val ids = events.mapTo(mutableSetOf()) { it.id }
                val latest = ledger.value
                save(latest.copy(
                    pendingEvents = latest.pendingEvents.filterNot { it.id in ids },
                    seenEvents = seenAfter(latest.seenEvents, events, now),
                    eventChecked = now, lastTarget = c.id.toString(),
                    planned = 0,
                ), durable = true)
                true
            }
        }
        if (!reserved) return record("已取消", "事件队列已变化")
        record("正在分析", "合并 ${events.size} 个新事件")
        if (!authorized()) return record("已取消")
        val plan = planner.decide(activity, state.contacts.filter { it.id == c.id.toString() })
        if (!authorized() || !planner.valid()) return record("已取消", "会话、来源或授权变化")
        if (!plan.speak) return record("模型决定沉默", plan.reason)
        plan.rejection(config, c.id.toString())?.let { return record("规则拒绝", it) }
        record("正在生成消息", plan.reason)
        val messages = try { planner.compose(plan) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            if (!runCatching { planner.valid() }.getOrDefault(false)) throw InvalidatedPlanException()
            throw PlannerRequestException()
        }
        if (messages.isEmpty()) return record("模型决定沉默", "生成模型没有返回可发送正文")
        val sentAt = System.currentTimeMillis()
        if (!authorized() || !planner.valid() || priorTasks(activeOnly = true) ||
            config.eventDue(sentAt, state.eventChecked, activity, targetActivity) > sentAt
        ) return record("已取消", "会话、授权或免打扰条件发生变化")
        val topic = plan.topic.trim().take(100)
        val reservation = Contact(c.id.toString(), sentAt, events.first().id, topic)
        val batch = Uuid.random()
        var expected: Conversation = c
        for ((i, text) in messages.withIndex()) {
            if (i > 0) delay(planner.delivery.delayMs())
            val job = currentCoroutineContext().job
            if (!planner.valid(expected) || priorTasks(activeOnly = true)) return record("已取消", "会话、来源或授权变化")
            val message = UIMessage.assistant(text).copy(
                modelId = if (plan.generate || plan.recall) planner.writer.id else planner.decisionModel.id,
                proactive = true, id = if (i == 0) batch else Uuid.random(),
                sequenceId = batch.takeIf { messages.size > 1 },
            )
            expected = appendWithReservation(
                first = i == 0,
                reserve = {
                    updateLedger(durable = true) { current ->
                        current.copy(
                            contacts = current.contacts.filter { sentAt - it.time < EVENT_TTL } + reservation,
                        )
                    }
                    record("正在发送", topic)
                },
                release = {
                    updateLedger(durable = true) { current ->
                        current.copy(
                            contacts = current.contacts.filterNot { it === reservation },
                        )
                    }
                },
            ) {
                chat.appendCompanion(expected, message) {
                    val current = System.currentTimeMillis()
                    job.isActive && authorized() && config.eventDue(current, state.eventChecked, activity, targetActivity) <= current
                }
            } ?: return record("已取消", "会话发生变化")
        }
        record("已完成", topic)
        if (config.notifyUser && authorized() && !foreground && NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            runCatching { koin.get<ChatNotificationManager>().companionNotification(c.id) }
        }
    }

}

class CompanionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ProactiveScheduler.tick()
        return Result.success()
    }
}
