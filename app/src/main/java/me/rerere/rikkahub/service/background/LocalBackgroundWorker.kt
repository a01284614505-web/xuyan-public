package me.rerere.rikkahub.service.background

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/** No ChatService generation loop, tools, memory retrieval, workspace, MCP, or device access. */
class LocalBackgroundWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("taskId") ?: return Result.failure()
        val tasks = BackgroundTasks.get(applicationContext)
        try {
            val task = tasks.claim(id)
            if (task == null) {
                tasks.nextQueuedAt(id)?.let { tasks.enqueue(id, it, successor = true) }
                return Result.success()
            }
            val message = when (task.kind) {
                BackgroundKind.REMINDER -> task.text
                BackgroundKind.COMPANION -> withTimeoutOrNull(120_000L) { companionMessage(task) }
            }
            tasks.finish(id, message)
            return Result.success()
        } catch (e: CancellationException) {
            // Keep RUNNING as the durable checkpoint; a restarted worker fails closed.
            throw e
        } catch (_: Exception) {
            // Network/provider exceptions may contain tokens, URLs or response bodies. Never persist/log them.
            tasks.finish(id, null, failed = true)
            return Result.failure()
        } finally {
            // Repairable by startup reconciliation if enqueue/storage fails. No request is replayed.
            withContext(NonCancellable) {
                try { tasks.wakeDependents(id) } catch (_: Exception) { /* Fail closed; retain durable state. */ }
            }
        }
    }

    private suspend fun companionMessage(task: BackgroundTask): String {
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsStore>().awaitLoaded()
        val model = settings.findModelById(task.modelId?.let(Uuid::parse))
            ?: error("模型不可用")
        val provider = model.findProvider(settings.providers)?.takeIf { it.enabled } ?: error("服务不可用")
        check(BackgroundTasks.get(applicationContext).canExecute(task.id)) { "授权或会话不可用" }
        val current = koin.get<SettingsStore>().settingsFlow.value
        check(current.findModelById(model.id) == model && model.findProvider(current.providers) == provider) {
            "模型或服务配置已变更"
        }
        val result = koin.get<ProviderManager>().getProviderByType(provider).generateText(
            providerSetting = provider,
            messages = listOf(
                UIMessage.system("你是续言。仅根据用户批准的话题，写一条简短、温和的简体中文陪伴消息。不要声称已执行任何操作，不创建任务，不调用工具。"),
                UIMessage.user(task.text),
            ),
            params = companionGenerationParams(model, task.id),
        )
        return result.message.toText().take(2000)
    }
}

/** Preserve reasoning options, but never allow custom request bodies to inject remote tools. */
internal fun companionGenerationParams(model: Model, taskId: String): TextGenerationParams {
    val allowedBodyKeys = setOf("thinking", "enable_thinking", "reasoning_effort", "reasoning", "top_k", "repetition_penalty")
    val safeModel = model.copy(tools = emptySet(), customBodies = emptyList())
    return TextGenerationParams(
        model = safeModel,
        reasoningLevel = ReasoningLevel.AUTO,
        customHeaders = model.customHeaders,
        customBody = model.customBodies.filter { it.key in allowedBodyKeys },
        tools = emptyList(),
        maxTokens = 512,
        sessionId = taskId,
    )
}
