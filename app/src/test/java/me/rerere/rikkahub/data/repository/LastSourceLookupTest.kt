package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LastSourceLookupTest {
    @Test fun adjacentSourcesShareOnlyOneReadPerScan() = runBlocking {
        var reads = 0
        val read: suspend (String) -> String? = { key -> reads++; key.takeUnless { it == "gone" } }
        val scan = lastSourceLookup(read)
        repeat(100) { assertEquals("a", scan("a")) }
        repeat(10) { assertNull(scan("gone")) }
        assertEquals(2, reads)
        assertEquals("a", scan("a"))
        assertEquals("a", lastSourceLookup(read)("a"))
        assertEquals(4, reads)
    }

    @Test fun failedReadIsNeverCachedUnderNewKey() = runBlocking {
        var fail = true
        val scan = lastSourceLookup<String, String> {
            if (it == "b" && fail) error("read failure")
            it
        }
        assertEquals("a", scan("a"))
        assertTrue(runCatching { scan("b") }.isFailure)
        fail = false
        assertEquals("b", scan("b"))
    }
}
