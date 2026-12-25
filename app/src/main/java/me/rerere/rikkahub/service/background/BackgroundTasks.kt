package me.rerere.rikkahub.service.background

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.utils.NotificationConfig
import me.rerere.rikkahub.utils.NotificationUtil
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.service.ChatService
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

private object BackgroundSerializer : Serializer<BackgroundState> {
    override val defaultValue = BackgroundState()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    override suspend fun readFrom(input: InputStream): BackgroundState = try {
        json.decodeFromString<BackgroundState>(input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        // Do not overwrite unreadable state with fresh consent.
        throw CorruptionException("后台任务记录无法读取", e)
    }
    override suspend fun writeTo(t: BackgroundState, output: OutputStream) {
        output.write(json.encodeToString(t).encodeToByteArray())
    }
}

/** Single-process, app-private control plane. Never exposed as an AI approval tool. */
class BackgroundTasks private constructor(private val context: Context) {
    companion object {
        private const val CHANNEL = "local_companion_reminders"
        @Volatile private var instance: BackgroundTasks? = null
        fun get(context: Context): BackgroundTasks = instance ?: synchronized(this) {
            instance ?: BackgroundTasks(context.applicationContext).also { instance = it }
        }
    }

    // Grants cannot be transferred by system backup or the app's settings/conversation export.
    private val store = DataStoreFactory.create(serializer = BackgroundSerializer) {
        File(context.noBackupFilesDir, "background-tasks.json")
    }
    private val lock = Mutex()
    val state = store.data.catch { emit(BackgroundState(storageError = true)) }
    private val manager get() = WorkManager.getInstance(context)
    private fun name(id: String) = "local-background-$id"

    suspend fun configure(enabled: Boolean, quietStart: Int, quietEnd: Int, dailyLimit: Int) = lock.withLock {
        require(quietStart in 0..23 && quietEnd in 0..23 && dailyLimit in 1..4)
        val updated = store.updateData { old ->
            old.copy(
                enabled = enabled, quietStart = quietStart, quietEnd = quietEnd, dailyLimit = dailyLimit,
                draftEpoch = if (enabled != old.enabled) UUID.randomUUID().toString() else old.draftEpoch,
                quietProposal = null,
                drafts = if (enabled) old.drafts else emptyList(),
            ).let {
                if (enabled) it.record("", "用户开启本地后台任务；每项仍需单独批准")
                else it.copy(tasks = it.tasks.map { task ->
                    if (task.status in activeStatuses) task.copy(status = BackgroundStatus.CANCELLED) else task
                }).record("", "用户关闭并撤销全部待执行任务")
            }
        }
        if (!enabled) updated.tasks.forEach { manager.cancelUniqueWork(name(it.id)) }
    }

    /** Called only by the explicit user confirmation UI. Not a model-callable method/tool. */
    suspend fun approve(kind: BackgroundKind, text: String, delayMinutes: Int, modelId: String?) = lock.withLock {
        require(text.isNotBlank() && text.length <= 500 && delayMinutes in 1..720)
        require(kind != BackgroundKind.COMPANION || modelId != null)
        val now = System.currentTimeMillis()
        val task = BackgroundTask(
            id = UUID.randomUUID().toString(), kind = kind, text = text.trim(),
            dueAt = now + delayMinutes * 60_000L, approvedAt = now, expiresAt = now + BackgroundPolicy.DAY,
            modelId = if (kind == BackgroundKind.COMPANION) modelId else null,
        )
        store.updateData {
            require(it.enabled) { "请先开启本地后台任务" }
            require(it.tasks.count { task -> task.status in activeStatuses } < 20) { "待执行任务已满" }
            it.copy(tasks = retainTasks(it.tasks + task))
                .record(task.id, "用户批准：${if (kind == BackgroundKind.REMINDER) "本地提醒" else "陪伴消息（工具禁用）"}")
        }
        // Persist first. Startup reconciliation covers a crash before enqueue.
        enqueue(task.id, task.dueAt)
    }

    /** Model-callable proposal only. No enqueue, approval, tools, or side effects outside private storage. */
    suspend fun propose(
        kind: BackgroundKind, text: String, dueAt: Long,
        conversationId: String, conversationCreatedAt: String, conversationTitle: String,
        modelId: String?, modelLabel: String?, epoch: String,
    ): String = lock.withLock {
        val now = System.currentTimeMillis()
        require(text.isNotBlank() && text.length <= 500)
        val expiry = BackgroundPolicy.followUpExpiry(now, dueAt)
        require(kind != BackgroundKind.COMPANION || modelId != null)
        val draft = BackgroundDraft(
            UUID.randomUUID().toString(), kind, text.trim(), dueAt, now, expiry,
            conversationId, conversationCreatedAt, conversationTitle.take(200), modelId, modelLabel, epoch,
        )
        var draftId = draft.id
        store.updateData { old ->
            require(old.enabled && old.draftEpoch == epoch) { "后台任务授权已关闭或变更" }
            val pending = old.drafts.filter { it.expiresAt > now && it.dueAt > now }
            val duplicate = pending.find {
                it.kind == draft.kind && it.text == draft.text && it.dueAt == draft.dueAt &&
                    it.conversationId == draft.conversationId && it.conversationCreatedAt == draft.conversationCreatedAt &&
                    it.modelId == draft.modelId && it.epoch == draft.epoch
            }
            if (duplicate != null) {
                draftId = duplicate.id
                return@updateData old
            }
            require(pending.size < 20) { "待确认草案已满" }
            old.copy(drafts = pending + draft).record(draft.id, "AI 提议本地任务，等待用户确认；尚未入队")
        }
        draftId
    }

    /** Only the local review dialog invokes this; models have no approval endpoint. */
    suspend fun approveDraft(reviewed: BackgroundDraft, dependsOnTaskId: String? = null) = lock.withLock {
        val snapshot = state.first()
        val now = System.currentTimeMillis()
        require(snapshot.enabled && snapshot.draftEpoch == reviewed.epoch)
        require(snapshot.drafts.any { it == reviewed }) { "草案已失效或已处理" }
        require(now >= reviewed.proposedAt && now < reviewed.expiresAt && reviewed.dueAt > now)
        if (dependsOnTaskId != null) {
            val parent = snapshot.tasks.find { it.id == dependsOnTaskId }
            require(parent != null && parent.id != reviewed.id &&
                parent.conversationId == reviewed.conversationId &&
                parent.conversationCreatedAt == reviewed.conversationCreatedAt &&
                (parent.status in activeStatuses || parent.status == BackgroundStatus.DONE))
        }
        val task = BackgroundTask(
            id = reviewed.id, kind = reviewed.kind, text = reviewed.text, dueAt = reviewed.dueAt,
            approvedAt = now, expiresAt = reviewed.expiresAt,
            conversationTitle = reviewed.conversationTitle, modelLabel = reviewed.modelLabel,
            modelId = if (reviewed.kind == BackgroundKind.COMPANION) reviewed.modelId else null,
            conversationId = reviewed.conversationId, conversationCreatedAt = reviewed.conversationCreatedAt,
            dependsOnTaskId = dependsOnTaskId,
        )
        require(targetAvailable(task)) { "会话不可用或正在处理消息，请稍后重试" }
        require(System.currentTimeMillis() < minOf(reviewed.dueAt, reviewed.expiresAt))
        store.updateData { old ->
            require(old.tasks.count { it.status in activeStatuses } < 20)
            require(old.tasks.none { it.id == task.id })
            old.copy(
                drafts = old.drafts.filterNot { it.id == reviewed.id },
                tasks = retainTasks(old.tasks + task),
            ).record(task.id, "用户确认准确内容、时间、模型和指定会话；任务已批准" +
                (dependsOnTaskId?.let { "；仅在指定前置任务成功后执行" } ?: ""))
        }
        enqueue(task.id, task.dueAt)
    }

    suspend fun proposeQuietHours(
        conversationId: String, createdAt: String, epoch: String, start: Int, end: Int,
    ) = lock.withLock {
        require(start in 0..23 && end in 0..23)
        val now = System.currentTimeMillis()
        store.updateData { old ->
            require(old.enabled && old.draftEpoch == epoch)
            val pending = old.quietProposal
            require(pending == null || now !in pending.proposedAt until pending.proposedAt + BackgroundPolicy.HOUR)
            old.copy(quietProposal = QuietProposal(conversationId, createdAt, epoch, now,
                old.quietStart, old.quietEnd, start, end)).record("", "助手提议调整静默时间，待确认")
        }
        Unit
    }

    suspend fun reviewQuietHours(proposal: QuietProposal, approve: Boolean) = lock.withLock {
        store.updateData { old ->
            require(old.enabled && old.quietProposal == proposal && old.draftEpoch == proposal.epoch)
            val cleared = old.copy(quietProposal = null)
            if (!approve) return@updateData cleared.record("", "已拒绝静默调整")
            require(System.currentTimeMillis() in proposal.proposedAt until proposal.proposedAt + BackgroundPolicy.HOUR)
            require(old.quietStart == proposal.oldStart && old.quietEnd == proposal.oldEnd)
            require(proposal.start in 0..23 && proposal.end in 0..23)
            cleared.copy(quietStart = proposal.start, quietEnd = proposal.end)
                .record("", "已批准静默时间 ${proposal.start}–${proposal.end} 时，原规则 ${old.quietStart}–${old.quietEnd} 时，可在本页恢复原值")
        }
        Unit
    }

    suspend fun dismissDraft(id: String) = lock.withLock {
        store.updateData { old ->
            if (old.drafts.none { it.id == id }) old
            else old.copy(drafts = old.drafts.filterNot { it.id == id }).record(id, "用户拒绝本地任务草案")
        }
    }

    suspend fun cancelConversation(conversationId: String) = lock.withLock {
        val updated = store.updateData { old ->
            if (old.quietProposal?.conversationId != conversationId &&
                old.drafts.none { it.conversationId == conversationId } &&
                old.tasks.none { it.conversationId == conversationId && it.status in activeStatuses }) return@updateData old
            old.copy(quietProposal = old.quietProposal?.takeUnless { it.conversationId == conversationId },
                drafts = old.drafts.filterNot { it.conversationId == conversationId }, tasks = old.tasks.map { task ->
                if (task.conversationId == conversationId && task.status in activeStatuses) {
                    task.copy(status = BackgroundStatus.CANCELLED)
                } else task
            }).record("", "会话删除，撤销绑定的后台任务")
        }
        updated.tasks.filter { it.conversationId == conversationId }.forEach { manager.cancelUniqueWork(name(it.id)) }
    }

    private suspend fun targetAvailable(task: BackgroundTask): Boolean {
        val id = task.conversationId ?: return true // Legacy notification-only tasks.
        val createdAt = task.conversationCreatedAt ?: return false
        return try {
            GlobalContext.get().get<ChatService>().backgroundTargetAvailable(Uuid.parse(id), createdAt)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** Keep the task and dependency identities. Older workers re-read dueAt under this lock. */
    suspend fun reschedule(reviewed: BackgroundTask, dueAt: Long) = lock.withLock {
        val now = System.currentTimeMillis()
        require(reviewed.status == BackgroundStatus.QUEUED && reviewed.conversationId != null)
        val expiry = BackgroundPolicy.followUpExpiry(now, dueAt)
        require(targetAvailable(reviewed))
        store.updateData { old ->
            require(reviewed in old.tasks && BackgroundPolicy.authorized(old.enabled, reviewed.approvedAt, reviewed.expiresAt, now))
            old.copy(tasks = old.tasks.map {
                if (it == reviewed) it.copy(dueAt = dueAt, approvedAt = now, expiresAt = expiry) else it
            }).record(reviewed.id, "用户重新批准时间，保留原会话、内容、模型与依赖")
        }
        enqueue(reviewed.id, dueAt, replace = true)
    }

    suspend fun cancel(id: String) = lock.withLock {
        val updated = store.updateData { old ->
            if (old.tasks.none { it.id == id && it.status in activeStatuses }) old
            else old.status(id, BackgroundStatus.CANCELLED).record(id, "用户撤销任务")
        }
        manager.cancelUniqueWork(name(id))
        enqueueDependents(updated, id)
    }

    private val activeStatuses = setOf(BackgroundStatus.QUEUED, BackgroundStatus.RUNNING, BackgroundStatus.COMMITTING)

    private fun retainTasks(tasks: List<BackgroundTask>, historyLimit: Int = 80): List<BackgroundTask> {
        val active = tasks.filter { it.status in activeStatuses }
        val parents = active.mapNotNull { it.dependsOnTaskId }.toSet()
        val required = tasks.filter { it.status in activeStatuses || it.id in parents }
        return required + tasks.filter { it !in required }.takeLast(historyLimit)
    }

    /** Only a selected local task's terminal event wakes dependents; no heartbeat or polling. */
    suspend fun wakeDependents(id: String) {
        enqueueDependents(state.first(), id)
    }

    private fun enqueueDependents(snapshot: BackgroundState, id: String) {
        val parent = snapshot.tasks.find { it.id == id } ?: return
        if (parent.status in activeStatuses) return
        snapshot.tasks.filter { it.status == BackgroundStatus.QUEUED && it.dependsOnTaskId == id }
            .forEach { enqueue(it.id, it.dueAt, successor = true) }
    }

    fun enqueue(id: String, at: Long, successor: Boolean = false, replace: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<LocalBackgroundWorker>()
            .setInputData(workDataOf("taskId" to id))
            .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        val policy = when {
            replace -> ExistingWorkPolicy.REPLACE
            successor -> ExistingWorkPolicy.APPEND_OR_REPLACE
            else -> ExistingWorkPolicy.KEEP
        }
        manager.enqueueUniqueWork(name(id), policy, request)
    }

    /** WorkManager owns process/reboot recovery. UI startup only repairs persist/enqueue gaps. */
    suspend fun reconcile() {
        lock.withLock {
            store.updateData { old ->
                val now = System.currentTimeMillis()
                val expired = old.tasks.filter { it.status == BackgroundStatus.QUEUED &&
                    !BackgroundPolicy.authorized(old.enabled, it.approvedAt, it.expiresAt, now) }
                    .fold(old) { state, task -> state.status(task.id, BackgroundStatus.BLOCKED)
                        .record(task.id, "恢复时授权过期或关闭；停止，不自动续权") }
                expired.tasks.filter { it.status == BackgroundStatus.COMMITTING }.fold(expired) { state, task ->
                    state.status(task.id, BackgroundStatus.INTERRUPTED).record(task.id, "提交过程被中断；可能已写入会话，请核对后重新批准")
                }
            }
        }
        val snapshot = state.first()
        snapshot.tasks.filter { it.status == BackgroundStatus.QUEUED }.forEach { enqueue(it.id, it.dueAt) }
    }

    suspend fun clearHistory() = lock.withLock {
        store.updateData { old -> old.copy(
            tasks = retainTasks(old.tasks, historyLimit = 0), activities = emptyList(),
        ) }
    }

    private fun notificationsAllowed(): Boolean {
        val notifications = NotificationManagerCompat.from(context)
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)
        return notifications.areNotificationsEnabled() && (channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE)
    }

    /** Re-read durable consent after every wake, and claim before any side effect (at most once). */
    suspend fun claim(id: String): BackgroundTask? = lock.withLock {
        var claimed: BackgroundTask? = null
        var deferredAt: Long? = null
        val now = System.currentTimeMillis()
        store.updateData { old ->
            val task = old.tasks.find { it.id == id } ?: return@updateData old
            if (task.status == BackgroundStatus.RUNNING || task.status == BackgroundStatus.COMMITTING) {
                return@updateData old.status(id, BackgroundStatus.INTERRUPTED)
                    .record(id, "上次执行被中断；为避免重复调用或提醒，请重新批准")
            }
            if (task.status != BackgroundStatus.QUEUED) return@updateData old
            if (!BackgroundPolicy.authorized(old.enabled, task.approvedAt, task.expiresAt, now) || !notificationsAllowed()) {
                return@updateData old.status(id, BackgroundStatus.BLOCKED).record(id, "授权已过期、已关闭或通知不可用；请重新批准")
            }
            if (task.dependsOnTaskId != null) {
                val parent = old.tasks.find { it.id == task.dependsOnTaskId }
                if (parent == null || (parent.status !in activeStatuses && parent.status != BackgroundStatus.DONE)) {
                    return@updateData old.status(id, BackgroundStatus.BLOCKED).record(id, "选中的本地前置任务未成功；停止，不自动续权")
                }
                if (parent.status != BackgroundStatus.DONE) {
                    return@updateData old.record(id, "等待用户选中的本地前置任务完成")
                }
            }
            val next = maxOf(task.dueAt, BackgroundPolicy.nextAllowed(
                now, ZoneId.systemDefault().id, old.quietStart, old.quietEnd,
                old.attemptsAt.toLongArray(), old.dailyLimit,
            ))
            if (next >= task.expiresAt) {
                return@updateData old.status(id, BackgroundStatus.BLOCKED).record(id, "免打扰或频率限制超过授权期限；请重新批准")
            }
            if (next > now) {
                deferredAt = next
                return@updateData old.record(id, "等待允许时段或频率窗口")
            }
            if (!targetAvailable(task)) {
                return@updateData old.status(id, BackgroundStatus.BLOCKED)
                    .record(id, "指定会话已删除、变更或正在处理消息；请稍后重新批准")
            }
            claimed = task
            old.copy(attemptsAt = old.attemptsAt.filter { it > now - BackgroundPolicy.DAY } + now)
                .let { state -> state.copy(tasks = state.tasks.map {
                    if (it.id == id) it.copy(status = BackgroundStatus.RUNNING, startedAt = now) else it
                }) }.record(id, if (now - task.dueAt >= 60_000L) {
                    "晚于计划 ${(now - task.dueAt) / 60_000L} 分钟，在批准时限内执行"
                } else "开始执行，授权、会话与通知已复验")
        }
        // Worker uses this timestamp to schedule a successor after its own work completes.
        if (deferredAt != null) return@withLock null
        claimed
    }

    suspend fun nextQueuedAt(id: String): Long? {
        val old = state.first()
        val task = old.tasks.find { it.id == id && it.status == BackgroundStatus.QUEUED } ?: return null
        if (task.dependsOnTaskId != null && old.tasks.find { it.id == task.dependsOnTaskId }?.status != BackgroundStatus.DONE) return null
        return maxOf(task.dueAt, BackgroundPolicy.nextAllowed(
            System.currentTimeMillis(), ZoneId.systemDefault().id, old.quietStart, old.quietEnd,
            old.attemptsAt.toLongArray(), old.dailyLimit,
        ))
    }

    /** Revalidate after model/settings loading, immediately before the external request. */
    suspend fun canExecute(id: String): Boolean = lock.withLock {
        val snapshot = state.first()
        val task = snapshot.tasks.find { it.id == id && it.status == BackgroundStatus.RUNNING }
            ?: return@withLock false
        targetAvailable(task) && deliveryAuthorized(snapshot, task)
    }

    private fun deliveryAuthorized(snapshot: BackgroundState, task: BackgroundTask): Boolean {
        val now = System.currentTimeMillis()
        return BackgroundPolicy.authorized(snapshot.enabled, task.approvedAt, task.expiresAt, now) &&
            notificationsAllowed() && BackgroundPolicy.nextAllowed(
                now, ZoneId.systemDefault().id, snapshot.quietStart, snapshot.quietEnd,
                snapshot.attemptsAt.filter { it != task.startedAt }.toLongArray(), snapshot.dailyLimit,
            ) <= now
    }

    @SuppressLint("MissingPermission")
    suspend fun finish(id: String, message: String?, failed: Boolean = false) = lock.withLock {
        val now = System.currentTimeMillis()
        val snapshot = state.first()
        val task = snapshot.tasks.find { it.id == id && it.status in setOf(BackgroundStatus.RUNNING, BackgroundStatus.COMMITTING) } ?: return@withLock
        if (failed && task.status == BackgroundStatus.COMMITTING) {
            store.updateData { it.status(id, BackgroundStatus.INTERRUPTED).record(id, "提交过程失败；可能已写入会话，请核对后重新批准") }
            return@withLock
        }
        if (!BackgroundPolicy.authorized(snapshot.enabled, task.approvedAt, task.expiresAt, now) || !notificationsAllowed()) {
            store.updateData { it.status(id, BackgroundStatus.BLOCKED).record(id, "完成前复验未通过；结果未发布") }
            return@withLock
        }
        if (failed || message.isNullOrBlank()) {
            store.updateData { it.status(id, BackgroundStatus.FAILED).record(id, "生成或通知失败；请检查模型与网络后重新批准") }
            return@withLock
        }
        // Recheck current quiet hours and limits, excluding only this task's reserved attempt.
        if (BackgroundPolicy.nextAllowed(now, ZoneId.systemDefault().id, snapshot.quietStart, snapshot.quietEnd, snapshot.attemptsAt.filter { it != task.startedAt }.toLongArray(), snapshot.dailyLimit) > now) {
            store.updateData { it.status(id, BackgroundStatus.BLOCKED).record(id, "免打扰或频率复验未通过；结果未发布，请重新批准") }
            return@withLock
        }
        if (!targetAvailable(task)) {
            store.updateData { it.status(id, BackgroundStatus.BLOCKED).record(id, "投递前会话复验未通过；未写入，请重新批准") }
            return@withLock
        }
        if (!deliveryAuthorized(snapshot, task)) {
            store.updateData { it.status(id, BackgroundStatus.BLOCKED).record(id, "提交前授权或时段复验未通过") }
            return@withLock
        }
        // Commit before any delivery: after process death RUNNING/COMMITTING are never replayed.
        // A crash can lose a delivery, but cannot write a duplicate after message/history deletion.
        store.updateData { it.status(id, BackgroundStatus.COMMITTING).record(id, "提交本次投递；中断不自动重放") }
        if (task.conversationId != null) {
            val delivered = GlobalContext.get().get<ChatService>().deliverBackgroundMessage(
                Uuid.parse(task.conversationId), requireNotNull(task.conversationCreatedAt), Uuid.parse(task.id), message.take(2000),
                authorized = { deliveryAuthorized(snapshot, task) },
            )
            if (!delivered) {
                store.updateData { it.status(id, BackgroundStatus.BLOCKED).record(id, "会话忙碌或已删除；未写入，请重新批准") }
                return@withLock
            }
        }
        // Commit before notification: a process death can lose an alert, but cannot send it twice.
        store.updateData { it.status(id, BackgroundStatus.DONE).record(id, if (task.conversationId == null) "已保存本地消息" else "已写入原会话", message.take(2000)) }
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(NotificationChannel(CHANNEL, "本地提醒与陪伴", NotificationManager.IMPORTANCE_DEFAULT))
        val launchIntent = task.conversationId?.let { conversationIntent(context, it) }
            ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
        val config = NotificationConfig().apply {
            title = if (task.kind == BackgroundKind.REMINDER) "续言 · 本地提醒" else "续言 · 陪伴消息"
            content = message.take(2000)
            autoCancel = true
            onlyAlertOnce = true
            category = NotificationCompat.CATEGORY_REMINDER
            contentIntent = launchIntent?.let { PendingIntent.getActivity(context, id.hashCode(), it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        }
        if (!deliveryAuthorized(snapshot, task)) {
            store.updateData { it.record(id, "本地消息已保存；通知前复验未通过，不发送通知") }
            return@withLock
        }
        val delivered = try {
            NotificationManagerCompat.from(context).notify(id.hashCode(), NotificationUtil.buildNotification(context, CHANNEL, config).build())
            true
        } catch (_: SecurityException) {
            false
        }
        store.updateData { it.record(id, if (delivered) "已提交系统通知（可在本页查看内容）" else "系统未接收通知；消息已保存在本页") }
    }
}
