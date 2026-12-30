package me.rerere.rikkahub.data.ai.subagents

import java.io.IOException
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.rerere.ai.provider.*
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.RequestBudgetPromptBroker
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class Xuyan207AgentRecoveryAuditTest {
    private val policy = SubagentSettings(enabled = true, concurrency = SubagentConcurrency.CUSTOM, customConcurrency = 1)
    private val tasks = listOf(
        SubagentTask("read", "inspect draft"),
        SubagentTask("review", "review findings", dependsOn = listOf("read")),
        SubagentTask("other", "independent"),
    )

    @Test fun failedProviderSkipsOnlyDependentsThenExplicitRetryUsesNewEvidence() = runTest {
        val calls = mutableListOf<String>()
        val provider = object : Provider<ProviderSetting> {
            override suspend fun listModels(providerSetting: ProviderSetting) = emptyList<Model>()
            override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): Flow<StreamChunk> = error("unexpected stream")
            override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): TextGenerationResult {
                val input = messages.last().toText()
                calls += input
                assertTrue(params.tools.isEmpty())
                assertFalse(messages.any { "PARENT_ONLY" in it.toText() })
                if ("inspect draft" in input && calls.count { "inspect draft" in it } == 1) throw IOException("offline")
                return TextGenerationResult("fixture", "fixture", UIMessage.assistant("NEW_EVIDENCE"), finishReason = "stop")
            }
        }
        val gate = SubagentGate()
        val settings = MutableStateFlow(policy)
        suspend fun submit(batch: List<SubagentTask>) =
            runSubagentBatch(batch, policy, { settings.value }, settings, gate, {}) { task, dependencies ->
                runIsolatedChild(task, dependencies, policy, Model(modelId = "fixture"), ProviderSetting.OpenAI(),
                    provider, Assistant(systemPrompt = "PARENT_ONLY"), BudgetPromptSource())
            }
        val first = submit(tasks)
        assertEquals(listOf(SubagentStatus.FAILED, SubagentStatus.SKIPPED, SubagentStatus.SUCCEEDED),
            first.tasks.map { it.status })
        assertEquals(2, calls.size)
        assertTrue(calls.none { "review findings" in it || "NEW_EVIDENCE" in it })
        val retry = submit(tasks.take(2))
        assertTrue(retry.tasks.all { it.status == SubagentStatus.SUCCEEDED })
        assertEquals(4, calls.size)
        assertTrue("review findings" in calls.last() && "NEW_EVIDENCE" in calls.last())
    }

    @Test fun disableWhileBusyDoesNotReviveSkippedChildrenOnReenable() = runTest {
        val settings = MutableStateFlow(policy)
        val gate = SubagentGate()
        val calls = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val job = async {
            runSubagentBatch(tasks, policy, { settings.value }, settings, gate, {}) { task, _ ->
                calls += task.id
                release.await()
                "done"
            }
        }
        runCurrent()
        assertEquals(listOf("read"), calls)
        settings.value = policy.copy(enabled = false)
        runCurrent()
        release.complete(Unit)
        assertEquals(listOf(SubagentStatus.SUCCEEDED, SubagentStatus.SKIPPED, SubagentStatus.SKIPPED),
            job.await().tasks.map { it.status })
        settings.value = policy
        runSubagentBatch(tasks.takeLast(1), policy, { settings.value }, settings, gate, {}) { task, _ ->
            calls += task.id
            "done"
        }
        assertEquals(listOf("read", "other"), calls)
    }

    @Test fun invalidGraphOrCapacityFailsBeforeDispatchThenExactLimitSucceeds() = runTest {
        val settings = MutableStateFlow(policy.copy(tasksPerBatch = 3))
        val gate = SubagentGate()
        val calls = mutableListOf<String>()
        suspend fun submit(batch: List<SubagentTask>) =
            runSubagentBatch(batch, settings.value, { settings.value }, settings, gate, {}) { task, _ ->
                calls += task.id
                "ok"
            }
        for (batch in listOf(emptyList(), tasks + SubagentTask("extra", "extra"),
            listOf(tasks.first(), tasks.first()), tasks.drop(1),
            listOf(tasks.first().copy(dependsOn = listOf("review")), tasks[1]))) {
            assertTrue(runCatching { submit(batch) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(calls.isEmpty())
        }
        assertTrue(submit(tasks).tasks.all { it.status == SubagentStatus.SUCCEEDED })
        assertEquals(listOf("other", "read", "review"), calls.sorted())
        assertTrue(calls.indexOf("read") < calls.indexOf("review"))
    }

    @Test fun childTimeoutReleasesSingleSlotAndSkipsOnlyBlockedReview() = runTest {
        val settings = MutableStateFlow(policy.copy(taskTimeoutSeconds = 1))
        val calls = mutableListOf<String>()
        val outcome = runSubagentBatch(tasks, settings.value, { settings.value }, settings, SubagentGate(), {}) { task, _ ->
            calls += task.id
            if (task.id == "read") kotlinx.coroutines.awaitCancellation()
            "ok"
        }
        assertEquals(listOf("read", "other"), calls)
        assertEquals(listOf(SubagentStatus.FAILED, SubagentStatus.SKIPPED, SubagentStatus.SUCCEEDED),
            outcome.tasks.map { it.status })
        assertEquals("ok", outcome.tasks.last().result)
    }

    @Test fun timedOutPromptCannotAuthorizeSameSessionRetryAfterHostSwitch() = runTest {
        val broker = RequestBudgetPromptBroker()
        val old = Uuid.random()
        val current = Uuid.random()
        broker.resumeHost(old)
        val prompt = RequestBudgetPrompt("chat", 1001, 1000, true, false, false, timeoutSeconds = 1)
        val first = async { broker.request(prompt) }
        runCurrent()
        val stale = broker.presentation.value.queue.single().id
        assertEquals(RequestBudgetDecision.CANCEL, broker.request(prompt))
        assertEquals(RequestBudgetDecision.CANCEL, first.await())
        broker.pauseHost(old)
        broker.resumeHost(current)
        val retry = async { broker.request(prompt) }
        runCurrent()
        val id = broker.presentation.value.queue.single().id
        assertFalse(broker.answer(current, "chat", stale, RequestBudgetDecision.SEND_ONCE))
        assertFalse(broker.answer(old, "chat", id, RequestBudgetDecision.SEND_ONCE))
        assertFalse(broker.answer(current, "chat", id, RequestBudgetDecision.REMOVE_TOOLS))
        assertFalse(retry.isCompleted)
        assertTrue(broker.answer(current, "chat", id, RequestBudgetDecision.SEND_ONCE))
        assertEquals(RequestBudgetDecision.SEND_ONCE, retry.await())
        assertTrue(broker.presentation.value.queue.isEmpty())
    }
}
