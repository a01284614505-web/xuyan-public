package me.rerere.rikkahub.data.ai.subagents

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import kotlin.time.TimeSource

@Serializable
enum class SubagentConcurrency { AUTO, CUSTOM, UNLIMITED }

@Serializable
data class SubagentSettings(
    val enabled: Boolean = false,
    val concurrency: SubagentConcurrency = SubagentConcurrency.AUTO,
    val customConcurrency: Int = 2,
    val tasksPerBatch: Int = 8,
    val taskTimeoutSeconds: Int = 120,
    val contextCharacters: Int = 16000,
    val resultCharacters: Int = 8000,
    val memberAssistantIds: Set<String> = emptySet(),
    val memberClockIds: Set<String> = emptySet(),
) {
    fun concurrencyLimit(): Int = when (concurrency) {
        SubagentConcurrency.AUTO -> recommendedSubagentConcurrency()
        SubagentConcurrency.CUSTOM -> customConcurrency.coerceAtLeast(1)
        SubagentConcurrency.UNLIMITED -> Int.MAX_VALUE
    }
}

// This recommendation is displayed in the settings card; custom and unlimited are never clamped to it.
fun recommendedSubagentConcurrency(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

@Serializable
data class SubagentTask(val id: String, val goal: String, val context: String = "", val dependsOn: List<String> = emptyList(), val member: String? = null)

@Serializable
enum class SubagentStatus { QUEUED, RUNNING, SUCCEEDED, FAILED, SKIPPED, INTERRUPTED, CANCELLED }

@Serializable
data class SubagentResult(
    val id: String,
    val status: SubagentStatus = SubagentStatus.QUEUED,
    val elapsedMs: Long? = null,
    val result: String? = null,
    val error: String? = null,
    val truncated: Boolean = false,
    val memberLabel: String? = null,
    val modelLabel: String? = null,
)

@Serializable
data class SubagentSnapshot(val tasks: List<SubagentResult>, val runId: String? = null) {
    fun interrupted(): SubagentSnapshot = copy(runId = null, tasks = tasks.map {
        if (it.status == SubagentStatus.QUEUED || it.status == SubagentStatus.RUNNING)
            it.copy(status = SubagentStatus.INTERRUPTED, error = "Interrupted; not retried automatically. A new approved batch is required to retry.")
        else it
    })
}

internal val subagentJson = Json { ignoreUnknownKeys = false; encodeDefaults = true }

internal data class RetainedSubagentText(val text: String, val truncated: Boolean)

/** UTF-16 budget: retain complete surrogate pairs only, normalize any lone surrogate to U+FFFD.
 * Keep the truncation marker in separate metadata so the stored result itself never exceeds the configured limit. */
internal fun truncateSubagentResult(input: String, limit: Int): RetainedSubagentText {
    val maximum = limit.coerceAtLeast(0)
    val result = StringBuilder(minOf(maximum, input.length))
    var index = 0
    while (index < input.length && result.length < maximum) {
        val first = input[index]
        if (first.isHighSurrogate() && index + 1 < input.length && input[index + 1].isLowSurrogate()) {
            if (maximum - result.length < 2) break
            result.append(first).append(input[index + 1])
            index += 2
        } else {
            result.append(if (first.isHighSurrogate() || first.isLowSurrogate()) '\uFFFD' else first)
            index++
        }
    }
    return RetainedSubagentText(result.toString(), index < input.length)
}

internal fun validateSubagentTasks(tasks: List<SubagentTask>, policy: SubagentSettings) {
    require(tasks.isNotEmpty() && tasks.size <= policy.tasksPerBatch.coerceAtLeast(1)) { "Invalid batch size (settings limit: ${policy.tasksPerBatch})" }
    val byId = tasks.associateBy { it.id }
    require(byId.size == tasks.size) { "Duplicate task id" }
    require(tasks.all { it.id.matches(Regex("[a-zA-Z0-9_-]{1,64}")) && it.goal.isNotBlank() &&
        it.goal.length.toLong() + it.context.length <= policy.contextCharacters.coerceAtLeast(1) &&
        it.dependsOn.distinct().size == it.dependsOn.size && it.dependsOn.all { d -> d in byId && d != it.id } }) {
        "Invalid task id, context size or dependency; see subagent settings."
    }
    val remaining = tasks.associate { it.id to it.dependsOn.size }.toMutableMap()
    val followers = tasks.flatMap { t -> t.dependsOn.map { it to t.id } }.groupBy({ it.first }, { it.second })
    val ready = ArrayDeque(remaining.filterValues { it == 0 }.keys)
    var visited = 0
    while (ready.isNotEmpty()) {
        visited++
        followers[ready.removeFirst()].orEmpty().forEach { next ->
            val count = checkNotNull(remaining[next]) - 1
            remaining[next] = count
            if (count == 0) ready.addLast(next)
        }
    }
    require(visited == tasks.size) { "Cyclic task dependency" }
}

/** Global, adjustable permit gate: only active requests hold permits, dependency waiters do not. */
internal class SubagentGate {
    private val mutex = Mutex()
    private val active = MutableStateFlow(0)

    suspend fun acquire(current: () -> SubagentSettings, updates: Flow<SubagentSettings>): Boolean {
        while (true) {
            val decision = mutex.withLock {
                val policy = current()
                when {
                    !policy.enabled -> false
                    active.value < policy.concurrencyLimit() -> { active.value += 1; true }
                    else -> null
                }
            }
            if (decision != null) return decision
            combine(active, updates) { count, policy -> !policy.enabled || count < policy.concurrencyLimit() }.first { it }
        }
    }

    suspend fun release() = withContext(NonCancellable) { mutex.withLock { check(active.value > 0); active.value -= 1 } }
}

/** Marker contains no user data. Creation is exclusive; interrupted requests can never silently repeat. */
internal class SubagentRunClaims(private val directory: File) {
    fun claim(conversationId: String, messageId: String, callId: String): Boolean {
        if (!directory.isDirectory) directory.mkdirs()
        check(directory.isDirectory) { "Cannot create private subagent execution ledger" }
        val identity = listOf(conversationId, messageId, callId).joinToString("\u0000")
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, hash).createNewFile()
    }
}

/** Live controls are opaque and scoped to the exact current batch; removed on completion or parent cancellation. */
internal object SubagentControls {
    private val runs = ConcurrentHashMap<String, Map<String, Job>>()
    fun register(runId: String, jobs: Map<String, Job>) { runs[runId] = jobs }
    fun unregister(runId: String) { runs.remove(runId) }
    fun cancel(runId: String, id: String) { runs[runId]?.get(id)?.cancel() }
}

/** Runs one bounded dependency graph and emits snapshots from its caller coroutine in stable input order. */
internal suspend fun runSubagentBatch(
    tasks: List<SubagentTask>,
    policy: SubagentSettings,
    current: () -> SubagentSettings,
    updates: Flow<SubagentSettings>,
    gate: SubagentGate,
    report: suspend (SubagentSnapshot) -> Unit,
    runId: String? = null,
    memberLabels: Map<String, Pair<String, String>> = emptyMap(),
    perform: suspend (SubagentTask, List<SubagentResult>) -> String,
): SubagentSnapshot = coroutineScope {
    require(policy.enabled) { "Subagents disabled" }
    validateSubagentTasks(tasks, policy)
    val states = tasks.associate { it.id to SubagentResult(it.id) }.toMutableMap()
    fun snapshot() = SubagentSnapshot(tasks.map { task ->
        val value = states.getValue(task.id)
        val label = memberLabels[task.id]
        value.copy(memberLabel = label?.first, modelLabel = label?.second)
    }, runId)
    val completed = tasks.associate { it.id to CompletableDeferred<SubagentResult>() }
    val changes = Channel<SubagentResult>(Channel.UNLIMITED)
    val jobs = tasks.associate { task ->
        task.id to launch(start = CoroutineStart.LAZY) {
            val dependencies = task.dependsOn.map { completed.getValue(it).await() }
            val outcome = if (dependencies.any { it.status != SubagentStatus.SUCCEEDED }) {
                SubagentResult(task.id, SubagentStatus.SKIPPED, error = "A dependency did not succeed")
            } else if (!gate.acquire(current, updates)) {
                SubagentResult(task.id, SubagentStatus.SKIPPED, error = "Subagents disabled before dispatch")
            } else {
                val started = TimeSource.Monotonic.markNow()
                try {
                    changes.send(SubagentResult(task.id, SubagentStatus.RUNNING))
                    val output = withTimeoutOrNull(policy.taskTimeoutSeconds.coerceAtLeast(1).toLong() * 1000) {
                        perform(task, dependencies)
                    }
                    when {
                        output == null -> SubagentResult(task.id, SubagentStatus.FAILED, started.elapsedNow().inWholeMilliseconds, error = "Task timed out; not automatically retried")
                        output.isBlank() -> SubagentResult(task.id, SubagentStatus.FAILED, started.elapsedNow().inWholeMilliseconds, error = "Provider returned no text")
                        else -> {
                            val retained = truncateSubagentResult(output, policy.resultCharacters.coerceAtLeast(1))
                            SubagentResult(task.id, SubagentStatus.SUCCEEDED, started.elapsedNow().inWholeMilliseconds,
                                result = retained.text, truncated = retained.truncated)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Never relay raw provider exception bodies (they can contain secrets/private request data).
                    SubagentResult(task.id, SubagentStatus.FAILED, started.elapsedNow().inWholeMilliseconds,
                        error = "Provider/resource error (${e.javaClass.simpleName}); not automatically retried")
                } finally {
                    gate.release()
                }
            }
            if (completed.getValue(task.id).complete(outcome)) changes.trySend(outcome)
        }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    val cancelled = SubagentResult(task.id, SubagentStatus.CANCELLED, error = "Cancelled; no automatic retry")
                    if (completed.getValue(task.id).complete(cancelled)) changes.trySend(cancelled)
                }
            }
        }
    }
    if (runId != null) SubagentControls.register(runId, jobs)
    try {
        report(snapshot())
        jobs.values.forEach { it.start() }
        var remaining = tasks.size
        while (remaining > 0) {
            val event = changes.receive()
            states[event.id] = event
            if (event.status != SubagentStatus.RUNNING) remaining--
            report(snapshot())
        }
        snapshot().copy(runId = null)
    } finally {
        if (runId != null) SubagentControls.unregister(runId)
        changes.close()
    }
}
