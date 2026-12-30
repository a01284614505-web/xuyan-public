package me.rerere.rikkahub.data.ai.subagents

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Independent user scenarios: failed configuration -> normal recovery, and ordinary Unicode. */
class SubagentIndependentBoundaryTest {
    private val policy = SubagentSettings(enabled = true, concurrency = SubagentConcurrency.CUSTOM,
        customConcurrency = 1, tasksPerBatch = 3, contextCharacters = 20, resultCharacters = 2)

    @Test fun invalidBatchesCannotLaunchCallsAndNextValidActionRecoversOnSameGate() = runBlocking {
        val updates = MutableStateFlow(policy)
        val gate = SubagentGate()
        val rejected = listOf(
            emptyList(),
            listOf(SubagentTask("a", "")),
            listOf(SubagentTask("a", "ok"), SubagentTask("a", "duplicate")),
            listOf(SubagentTask("a", "ok", dependsOn = listOf("missing"))),
            listOf(SubagentTask("a", "ok", dependsOn = listOf("a"))),
            listOf(SubagentTask("a", "ok", dependsOn = listOf("b")), SubagentTask("b", "ok", dependsOn = listOf("a"))),
            listOf(SubagentTask("id/other", "ok")),
            listOf(SubagentTask("a", "a".repeat(21))),
            (1..4).map { SubagentTask("t$it", "ok") }
        )
        var calls = 0
        withTimeout(5000) {
            for ((i, bad) in rejected.withIndex()) {
                val failure = runCatching { runSubagentBatch(bad, policy, { updates.value }, updates, gate, {}) { _, _ -> calls++; "no" } }
                assertTrue("case $i should fail", failure.isFailure)
                assertEquals("case $i caused an unexpected provider call", i, calls)
                val valid = runSubagentBatch(listOf(SubagentTask("ok$i", "short")), policy, { updates.value }, updates, gate, {}) { _, _ -> calls++; "ok" }
                assertEquals(SubagentStatus.SUCCEEDED, valid.tasks.single().status)
                assertEquals(i + 1, calls)
            }
        }
    }

    @Test fun truncatingOrdinaryEmojiMustNotProduceMalformedUtf16OrPreventNextBatch() = runBlocking {
        val updates = MutableStateFlow(policy)
        val gate = SubagentGate()
        withTimeout(5000) {
            val result = runSubagentBatch(listOf(SubagentTask("unicode", "summarize")), policy,
                { updates.value }, updates, gate, {}) { _, _ -> "A🐢B" }
            val output = result.tasks.single().result.orEmpty()
            for (i in output.indices) {
                val c = output[i]
                assertFalse("orphan high surrogate at $i", c.isHighSurrogate() && (i == output.lastIndex || !output[i + 1].isLowSurrogate()))
                assertFalse("orphan low surrogate at $i", c.isLowSurrogate() && (i == 0 || !output[i - 1].isHighSurrogate()))
            }
            assertEquals(SubagentStatus.SUCCEEDED, result.tasks.single().status)
            val next = runSubagentBatch(listOf(SubagentTask("next", "normal")), policy,
                { updates.value }, updates, gate, {}) { _, _ -> "ok" }
            assertEquals("ok", next.tasks.single().result)
        }
    }
}
