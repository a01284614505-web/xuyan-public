package me.rerere.rikkahub.data.rp

import org.junit.Assert.*
import org.junit.Test

class WorldFileIndependentBoundaryTest {
    @Test fun nestedDuplicateWorldKeywordMustFailAndValidRetryRetainsKeyword() {
        val bad = """{"entries":{"0":{"uid":0,"key":["Old"],"k\u0065y":["New"],"content":"ENTRY","disable":false,"constant":false,"position":1}}}"""
        assertTrue("duplicate key silently changes activation", runCatching { WorldImporter.parseFile(bad.toByteArray(), "bad") }.isFailure)
        val good = """{"entries":{"0":{"uid":0,"key":["New"],"content":"ENTRY","disable":false,"constant":false,"position":1}}}"""
        val book = WorldImporter.parseFile(good.toByteArray(), "good").book
        assertEquals(listOf("New"), book.rows.single().keys)
    }

    @Test fun selectingWorldBookFromStitchedFileDoesNotRetainPeerRoleOrPresetData() {
        val mixed = """{"name":"Sample","description":"PEER_CARD_MARKER","prompts":[{"identifier":"p","content":"PEER_PRESET_MARKER"}],"entries":{"0":{"uid":0,"key":["New"],"content":"WORLD_ENTRY","disable":false,"constant":false,"position":1}}}"""
        val book = WorldImporter.parseFile(mixed.toByteArray(), "mixed").book
        assertEquals("WORLD_ENTRY", book.rows.single().text)
        assertFalse(book.original.toString().contains("PEER_CARD_MARKER"))
        assertFalse(book.original.toString().contains("PEER_PRESET_MARKER"))
    }
}
