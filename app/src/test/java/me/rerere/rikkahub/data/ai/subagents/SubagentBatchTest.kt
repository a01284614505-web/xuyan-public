package me.rerere.rikkahub.data.ai.subagents

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SubagentBatchTest {
    private val tasks = (1..4).map { SubagentTask("t$it", "Task $it") }
    private fun policy(n: Int) = SubagentSettings(enabled = true, concurrency = SubagentConcurrency.CUSTOM, customConcurrency = n)

    @Test fun `custom and unlimited honor user concurrency without hidden cap`() = runBlocking {
        for (p in listOf(policy(1), policy(2), policy(4), policy(4).copy(concurrency = SubagentConcurrency.UNLIMITED))) {
            val f = MutableStateFlow(p)
            var active = 0
            var peak = 0
            val result = withTimeout(5000) {
                runSubagentBatch(tasks, p, { f.value }, f, SubagentGate(), {}) { task, _ ->
                    active++
                    peak = maxOf(peak, active)
                    delay(40)
                    active--
                    task.goal
                }
            }
            assertEquals(minOf(4, p.concurrencyLimit()), peak)
            assertEquals(tasks.map { it.id }, result.tasks.map { it.id })
            assertTrue(result.tasks.all { it.status == SubagentStatus.SUCCEEDED })
        }
    }

    @Test fun `increasing concurrency dispatches queued work while first task is still running`() = runBlocking {
        val p = policy(1)
        val f = MutableStateFlow(p)
        val running = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val job = async {
            runSubagentBatch(tasks.take(2), p, { f.value }, f, SubagentGate(), {}) { t, _ ->
                if (t.id == "t1") running.complete(Unit) else second.complete(Unit)
                release.await()
                t.goal
            }
        }
        withTimeout(5000) {
            running.await()
            yield()
            assertFalse(second.isCompleted)
            f.value = policy(2)
            second.await()
            release.complete(Unit)
            assertTrue(job.await().tasks.all { it.status == SubagentStatus.SUCCEEDED })
        }
    }

    @Test fun `lowering concurrency permits in flight jobs to finish before starting another`() = runBlocking {
        val p = policy(2)
        val f = MutableStateFlow(p)
        val progress = MutableStateFlow(SubagentSnapshot(emptyList()))
        val firstRelease = CompletableDeferred<Unit>()
        val nextRelease = CompletableDeferred<Unit>()
        val job = async {
            runSubagentBatch(tasks.take(3), p, { f.value }, f, SubagentGate(), { progress.value = it }) { t, _ ->
                if (t.id == "t1") firstRelease.await() else nextRelease.await()
                t.goal
            }
        }
        withTimeout(5000) {
            progress.firstMatching { it.tasks.count { t -> t.status == SubagentStatus.RUNNING } == 2 }
            f.value = policy(1)
            firstRelease.complete(Unit)
            progress.firstMatching { it.tasks.any { t -> t.id == "t1" && t.status == SubagentStatus.SUCCEEDED } }
            assertEquals(SubagentStatus.QUEUED, progress.value.tasks.single { it.id == "t3" }.status)
            nextRelease.complete(Unit)
            assertTrue(job.await().tasks.all { it.status == SubagentStatus.SUCCEEDED })
        }
    }

    @Test fun `shared global gate limits two simultaneous chat batches`() = runBlocking {
        val p = policy(2)
        val f = MutableStateFlow(p)
        val gate = SubagentGate()
        var active = 0
        var peak = 0
        suspend fun batch() = runSubagentBatch(tasks, p, { f.value }, f, gate, {}) { _, _ ->
            active++
            peak = maxOf(peak, active)
            delay(30)
            active--
            "ok"
        }
        withTimeout(5000) {
            val a = async { batch() }
            val b = async { batch() }
            assertTrue((a.await().tasks + b.await().tasks).all { it.status == SubagentStatus.SUCCEEDED })
            assertEquals(2, peak)
        }
    }

    @Test fun `disabling while running allows in flight completion but stops queued calls`() = runBlocking {
        val p = policy(1)
        val f = MutableStateFlow(p)
        val progress = MutableStateFlow(SubagentSnapshot(emptyList()))
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val job = async {
            runSubagentBatch(tasks, p, { f.value }, f, SubagentGate(), { progress.value = it }) { _, _ ->
                calls++
                release.await()
                "ok"
            }
        }
        withTimeout(5000) {
            progress.firstMatching { it.tasks.any { task -> task.status == SubagentStatus.RUNNING } }
            f.value = p.copy(enabled = false)
            release.complete(Unit)
            val result = job.await()
            assertEquals(1, calls)
            assertEquals(1, result.tasks.count { it.status == SubagentStatus.SUCCEEDED })
            assertEquals(3, result.tasks.count { it.status == SubagentStatus.SKIPPED })
        }
    }

    @Test fun `failure skips dependent tasks but preserves independent successful work`() = runBlocking {
        val p = policy(2)
        val f = MutableStateFlow(p)
        val t = listOf(SubagentTask("a", "a"), SubagentTask("b", "b", dependsOn = listOf("a")), SubagentTask("c", "c"), SubagentTask("d", "d", dependsOn = listOf("c")))
        val calls = mutableListOf<String>()
        val result = runSubagentBatch(t, p, { f.value }, f, SubagentGate(), {}) { task, dependencies ->
            calls += task.id
            if (task.id == "a") error("fake 429 confidential body")
            if (task.id == "d") assertEquals("c", dependencies.single().result)
            task.id
        }
        assertEquals(listOf(SubagentStatus.FAILED, SubagentStatus.SKIPPED, SubagentStatus.SUCCEEDED, SubagentStatus.SUCCEEDED), result.tasks.map { it.status })
        assertFalse("b" in calls)
        assertFalse(result.tasks.first().error.orEmpty().contains("confidential"))
    }

    @Test fun `individual cancellation leaves other tasks and dependents correctly resolved`() = runBlocking {
        val p = policy(2)
        val f = MutableStateFlow(p)
        val progress = MutableStateFlow(SubagentSnapshot(emptyList()))
        val release = CompletableDeferred<Unit>()
        val t = listOf(SubagentTask("a", "a"), SubagentTask("b", "b"), SubagentTask("c", "c", dependsOn = listOf("a")))
        val job = async {
            runSubagentBatch(t, p, { f.value }, f, SubagentGate(), { progress.value = it }, runId = "test-run") { task, _ -> release.await(); task.id }
        }
        withTimeout(5000) {
            progress.firstMatching { it.tasks.count { task -> task.status == SubagentStatus.RUNNING } == 2 }
            SubagentControls.cancel("test-run", "a")
            progress.firstMatching { it.tasks.any { task -> task.id == "a" && task.status == SubagentStatus.CANCELLED } }
            release.complete(Unit)
            assertEquals(listOf(SubagentStatus.CANCELLED, SubagentStatus.SUCCEEDED, SubagentStatus.SKIPPED), job.await().tasks.map { it.status })
        }
    }

    @Test fun `stopping parent cancels active worker and releases global permit for next batch`() = runBlocking {
        val p = policy(1)
        val f = MutableStateFlow(p)
        val gate = SubagentGate()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val job = async {
            runSubagentBatch(tasks.take(2), p, { f.value }, f, gate, {}) { _, _ ->
                started.complete(Unit)
                try { CompletableDeferred<String>().await() } finally { cancelled.complete(Unit) }
            }
        }
        withTimeout(5000) {
            started.await()
            job.cancelAndJoin()
            cancelled.await()
            val next = runSubagentBatch(tasks.take(1), p, { f.value }, f, gate, {}) { _, _ -> "ok" }
            assertEquals(SubagentStatus.SUCCEEDED, next.tasks.single().status)
        }
    }

    @Test fun `reject cycles and invalid batch before any dispatch`() = runBlocking {
        val p = policy(2)
        val f = MutableStateFlow(p)
        var calls = 0
        val invalid = listOf(SubagentTask("a", "a", dependsOn = listOf("b")), SubagentTask("b", "b", dependsOn = listOf("a")))
        val error = runCatching { runSubagentBatch(invalid, p, { f.value }, f, SubagentGate(), {}) { _, _ -> calls++; "bad" } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(0, calls)
    }

    @Test fun `claims survive reopen and interrupted snapshot retains completed results`() {
        val dir = Files.createTempDirectory("subagent-claims").toFile()
        try {
            assertTrue(SubagentRunClaims(dir).claim("chat", "msg", "call"))
            assertFalse(SubagentRunClaims(dir).claim("chat", "msg", "call"))
            assertTrue(SubagentRunClaims(dir).claim("chat", "new-msg", "call"))
            assertTrue(SubagentRunClaims(dir).claim("other-chat", "msg", "call"))
            val snapshot = SubagentSnapshot(listOf(SubagentResult("a", SubagentStatus.SUCCEEDED, result = "ok"), SubagentResult("b", SubagentStatus.RUNNING)))
            val restored = subagentJson.decodeFromString<SubagentSnapshot>(subagentJson.encodeToString(snapshot)).interrupted()
            assertEquals("ok", restored.tasks.first().result)
            assertEquals(SubagentStatus.INTERRUPTED, restored.tasks.last().status)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `retained result respects UTF16 budget and normalizes invalid surrogate units`() = runBlocking {
        val p = policy(1).copy(resultCharacters = 2)
        val f = MutableStateFlow(p)
        val task = tasks.take(1)
        val emoji = "A\uD83D\uDC22B"
        val result = runSubagentBatch(task, p, { f.value }, f, SubagentGate(), {}) { _, _ -> emoji }.tasks.single()
        assertEquals("A", result.result)
        assertTrue(result.truncated)
        assertTrue(result.result.orEmpty().length <= p.resultCharacters)
        assertEquals(RetainedSubagentText("A\uD83D\uDC22", true), truncateSubagentResult(emoji, 3))
        assertEquals(RetainedSubagentText("\uFFFDX\uFFFD", false), truncateSubagentResult("\uD83DX\uDC22", 3))
        assertEquals(RetainedSubagentText("", true), truncateSubagentResult("\uD83D\uDC22", 1))
        val restored = subagentJson.decodeFromString<SubagentSnapshot>(subagentJson.encodeToString(SubagentSnapshot(listOf(result))))
        assertEquals(result, restored.tasks.single())
    }

    @Test fun `policy serialization retains independent task and concurrency choices`() {
        val policy = policy(17).copy(tasksPerBatch = 23, taskTimeoutSeconds = 67, resultCharacters = 1234)
        val restored = subagentJson.decodeFromString<SubagentSettings>(subagentJson.encodeToString(policy))
        assertEquals(policy, restored)
        assertEquals(17, restored.concurrencyLimit())
        assertFalse(SubagentSettings().enabled)
    }
}

private suspend fun <T> MutableStateFlow<T>.firstMatching(predicate: (T) -> Boolean) =
    first { predicate(it) }
