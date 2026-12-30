package me.rerere.rikkahub.data.rp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Independent user-oriented checks, not a repeat of the developer's root-selection matrix. */
class RpImportIndependentBoundaryTest {
    @Test
    fun pastedCardWithDuplicateNestedFieldsMustNotSilentlyOverwriteThenCanRetry() {
        // A novice copied two revisions into the same v2 data object. Last-key-wins loses data.
        val stitched = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"First","\u006eame":"Second","description":"A"}}"""
        assertTrue("duplicate decoded key nested inside card data was accepted",
            runCatching { RpImportPreflight.card(stitched.toByteArray()) }.isFailure)
        // Identical key names in *different* objects are normal, not a duplicate-key error.
        val fixed = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Second","description":"A","character_book":{"entries":[{"name":"One","content":"A"},{"name":"Two","content":"B"}]}}}"""
        assertEquals("Second", RpImportPreflight.card(fixed.toByteArray()).first.profile.character)
    }

    @Test
    fun namedTranscriptMessagesAreNotLegacyExecutableScriptsAndCorrectScriptStillImports() {
        // Typical conversation export with participant names, role, and content.
        val transcript = """[{"name":"Iris","role":"assistant","content":"A fictional greeting"},{"name":"Player","role":"user","content":"Reply"}]"""
        val parsed = RpImportPreflight.parse(transcript)
        val report = RpImportPreflight.inspect(parsed)
        assertEquals(setOf(RpImportPreflight.Kind.CHAT), report.root.map { it.kind }.toSet())
        assertTrue("wrong script slot must reject a chat transcript",
            runCatching { RpImportPreflight.scripts(parsed) }.isFailure)
        val actualScript = RpImportPreflight.parse("""[{"type":"script","name":"Unexecuted","content":"test fixture"}]""")
        assertTrue(runCatching { RpImportPreflight.scripts(actualScript) }.isSuccess)
    }
}
