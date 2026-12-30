package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RpDiscussionTest {
    private val question = "先别写医院，讨论一下人物设定"

    @Test fun rewriteRejectsOldPreviewAndRepeatedSubmit() = runBlocking {
        val rewrite = RpRewrite(71)
        val sent = mutableListOf<Int?>()
        val first = rewrite.choose(false)!!
        val old = CompletableDeferred<String>()
        val late = async(start = CoroutineStart.UNDISPATCHED) {
            rewrite.preview(first) { old.await() }
        }
        val next = rewrite.choose(true) { 42 }!!
        rewrite.submit(next) { error("not previewed") }
        old.complete("stale")
        assertNull(late.await())
        assertEquals("42", rewrite.preview(next) { it.toString() })
        rewrite.submit(first) { error("stale") }
        repeat(2) { rewrite.submit(next) { sent += it } }
        assertEquals(listOf(42), sent)
        assertNull(rewrite.choose(false))
    }

    @Test fun rewriteFailureCloseAndRetryWithSameValue() = runBlocking {
        val rewrite = RpRewrite(71)
        val current = rewrite.choose(false) { error("must not draw") }!!
        assertTrue(runCatching { rewrite.preview(current) { error("offline") } }.isFailure)
        rewrite.submit(current) { error("failed preview") }
        val next = rewrite.choose(true) { 71 }!!
        assertEquals("71", rewrite.preview(next) { it.toString() })
        rewrite.close()
        rewrite.submit(next) { error("cancelled") }
    }

    @Test fun cancelRetryAndLateProvider() = runBlocking {
        val window = RpDiscussion()
        val old = CompletableDeferred<String>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            window.ask(question) { old.await() }
        }
        assertFalse(window.ask(question) { error("double send") })
        window.cancel()
        assertTrue(window.ask(question) { "新回复" })
        old.complete("过期")
        assertFalse(first.await())
        assertEquals(listOf(question to "新回复"), window.turns)
    }

    @Test fun regenerateReplacesOnlyLastAfterSuccess() = runBlocking {
        val window = RpDiscussion()
        window.ask("姓名") { "林" }
        window.ask(question) { "旧回答" }
        val failure = runCatching { window.ask(null) { error("offline") } }
        assertTrue(failure.isFailure)
        assertEquals("旧回答", window.turns.last().second)
        window.ask(null) {
            assertEquals(listOf("姓名" to "林"), it.prefix)
            assertEquals(question, it.question)
            "新回答"
        }
        assertEquals(listOf("姓名" to "林", question to "新回答"), window.turns)
    }

    @Test fun explicitSelectionIsSingleUseAndBoundToAnswer() = runBlocking {
        val window = RpDiscussion()
        window.ask(question) { "医院，怕冷，不要写" }
        val old = window.turns.last()
        assertNull(window.takeSelection(old, 0, 0))
        window.ask(null) { "医院，怕冷，其他" }
        assertNull(window.takeSelection(old, 3, 5))
        val current = window.turns.last()
        assertEquals("怕冷", window.takeSelection(current, 3, 5))
        assertNull(window.takeSelection(current, 3, 5))
    }

    @Test fun closeInvalidatesPendingAndNewBranchStartsEmpty() = runBlocking {
        val a = RpDiscussion()
        val b = RpDiscussion()
        a.ask(question) { "医院" }
        val turn = a.turns.last()
        assertFalse(a.ask("继续") {
            a.close()
            "迟到"
        })
        assertNull(a.takeSelection(turn, 0, 2))
        assertFalse(a.ask(question) { error("closed") })
        assertTrue(b.ask("新支") {
            assertTrue(it.prefix.isEmpty())
            "新"
        })
    }
}
