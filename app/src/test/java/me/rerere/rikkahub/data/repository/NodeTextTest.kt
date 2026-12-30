package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CancellationException

class NodeTextTest {
    @Test fun largeUnicodeRowSurvivesPageRecovery() = runBlocking {
        val original = "文".repeat(32767) + "🧭" + "a".repeat(2200000) + "尾"
        val restored = readNodeText(original.codePointCount(0, original.length)) { start, size ->
            val begin = original.offsetByCodePoints(0, start - 1)
            original.substring(begin, original.offsetByCodePoints(begin, size))
        }
        assertEquals(original, restored)
    }

    @Test(expected = IllegalStateException::class)
    fun truncatedRowAbortsLoad() {
        runBlocking { readNodeText(4) { _, _ -> "abc" } }
    }

    @Test(expected = CancellationException::class)
    fun cancellationEscapesWithoutReturningPartialHistory() {
        runBlocking { readNodeText(40000) { start, size ->
            if (start > 1) throw CancellationException()
            "a".repeat(size)
        } }
    }
}
