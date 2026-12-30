package me.rerere.rikkahub.data.rp

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

/** Synthetic only. Exercise the real importer/assembler and the transaction used by ChatService. */
class RpPresetMacroPersistenceTest {
    private val preset = RpImportPreflight.preset(
        """{"prompts":[
            {"identifier":"read","content":"before=[{{getvar::counter}}]","enabled":true},
            {"identifier":"write","content":"next={{incvar counter}}","enabled":true},
            {"identifier":"chatHistory","marker":true,"enabled":true}
        ]}"""
    ).first
    private val fresh = RpConfig(enabled = true, preset = preset)

    private fun prepare(rp: RpConfig, tx: RpPresetMacroTransaction, history: List<UIMessage>,
                        expectedBefore: String, expectedNext: String) {
        val result = RpAssembler.assemble(rp.copy(macroBaseline = tx.baseline, macroSeed = tx.seed),
            history, mvuHistory = history)
        assertEquals("before=[$expectedBefore]", result.messages[0].toText())
        assertEquals("next=$expectedNext", result.messages[1].toText())
        tx.stage(result.presetMacroValues)
    }

    @Test
    fun completedTurnCarriesForwardAndSurvivesSerialization() {
        val user = UIMessage.user("First")
        val tx = RpPresetMacroTransaction(fresh, listOf(user), null, null, false)
        prepare(fresh, tx, listOf(user), "", "1")
        val reply = UIMessage.assistant("Completed")
        val history = listOf(user, reply)
        val persisted = tx.completedConfig(fresh, history, reply.id, reply.id)
        assertEquals(mapOf("counter" to "1"), persisted.presetMacroState(history))
        assertEquals(persisted, tx.completedConfig(persisted, history, reply.id, reply.id))
        val reopened = Json.decodeFromString<RpConfig>(Json.encodeToString(persisted))
        val next = history + UIMessage.user("Next")
        val nextTx = RpPresetMacroTransaction(reopened, next, null, null, false)
        prepare(reopened, nextTx, next, "1", "2")
        assertTrue(fresh.extensions.presetMacroCheckpoints.isEmpty())
    }

    @Test
    fun previewToolRetryAndCancelledTurnsDoNotIncrementCommittedState() {
        val user = UIMessage.user("Do it")
        val history = listOf(user)
        val tx = RpPresetMacroTransaction(fresh, history, null, null, false)
        repeat(3) {
            val preview = RpAssembler.assemble(fresh, history)
            assertEquals("before=[]", preview.messages.first().toText())
            prepare(fresh, tx, history, "", "1")
        }
        // Tool prepares share an immutable baseline; discarding the transaction writes nothing.
        val retry = RpPresetMacroTransaction(fresh, history, null, null, false)
        prepare(fresh, retry, history, "", "1")
        assertEquals(emptyMap<String, String>(), fresh.presetMacroState(history))
    }

    @Test
    fun approvalResumeUsesCommittedBaselineAndStableSeedOnly() {
        val user = UIMessage.user("Tool")
        val history = listOf(user)
        val tx = RpPresetMacroTransaction(fresh, history, null, 123, false)
        prepare(fresh, tx, history, "", "1")
        val partial = UIMessage.assistant("Pending").copy(rpPresetMacroPending = tx.pending())
        val resumedHistory = history + partial
        val resumed = RpPresetMacroTransaction(fresh, resumedHistory, partial.id, null, true)
        assertEquals(123, resumed.seed)
        assertTrue(resumed.resumedFromPending)
        assertTrue(resumed.baseline.isEmpty())
        prepare(fresh, resumed, resumedHistory, "", "1")
        val final = partial.copy(parts = UIMessage.assistant("Completed").parts, rpPresetMacroPending = null)
        val committed = resumed.completedConfig(fresh, history + final, final.id, final.id)
        assertEquals("1", committed.presetMacroState(history + final)["counter"])
        val alteredUser = user.copy(parts = UIMessage.user("Edited").parts)
        val foreign = RpPresetMacroTransaction(fresh, listOf(alteredUser, partial), partial.id, null, true)
        assertFalse(foreign.resumedFromPending)
    }

    @Test
    fun regenerateEarlierVariantAndForkDoNotBorrowLaterVariables() {
        val user = UIMessage.user("First")
        val initial = RpPresetMacroTransaction(fresh, listOf(user), null, null, false)
        prepare(fresh, initial, listOf(user), "", "1")
        val firstReply = UIMessage.assistant("A")
        val first = listOf(user, firstReply)
        val firstRp = initial.completedConfig(fresh, first, firstReply.id, firstReply.id)
        val secondUser = UIMessage.user("Next")
        val next = first + secondUser
        val nextTx = RpPresetMacroTransaction(firstRp, next, null, null, false)
        prepare(firstRp, nextTx, next, "1", "2")
        val secondReply = UIMessage.assistant("B")
        val full = next + secondReply
        val laterRp = nextTx.completedConfig(firstRp, full, secondReply.id, secondReply.id)

        val regen = RpPresetMacroTransaction(laterRp, listOf(user), null, null, false)
        prepare(laterRp, regen, listOf(user), "", "1")
        val replacement = UIMessage.assistant("Alternative")
        val changed = listOf(user, replacement, secondUser, secondReply)
        val changedRp = regen.completedConfig(laterRp, changed, replacement.id, replacement.id)
        assertEquals("1", changedRp.presetMacroState(changed)["counter"])
        assertEquals("2", changedRp.presetMacroState(full)["counter"])
        assertEquals("1", changedRp.forkPresetMacroState(first).presetMacroState(first)["counter"])
        assertTrue(changedRp.forkPresetMacroState(first).presetMacroState(full).values.none { it == "2" })
        assertTrue(fresh.presetMacroState(full).isEmpty())
        assertTrue(changedRp.copy(profile = RpProfile(character = "Other")).presetMacroState(full).isEmpty())
    }

    @Test
    fun cancelledContinuationRecoversOnlyTheAlreadyCommittedBaseline() {
        val user = UIMessage.user("Start")
        val first = RpPresetMacroTransaction(fresh, listOf(user), null, null, false)
        prepare(fresh, first, listOf(user), "", "1")
        val reply = UIMessage.assistant("Done")
        val original = listOf(user, reply)
        val saved = first.completedConfig(fresh, original, reply.id, reply.id)
        val continuing = RpPresetMacroTransaction(saved, original, reply.id, null, false)
        prepare(saved, continuing, original, "1", "2")
        val cancelled = reply.copy(parts = UIMessage.assistant("Done but incomplete continuation").parts,
            rpPresetMacroPending = continuing.pending())
        assertEquals("1", saved.presetMacroState(listOf(user, cancelled))["counter"])
        val wrongBranch = listOf(user.copy(parts = UIMessage.user("Edited").parts), cancelled)
        assertTrue(saved.presetMacroState(wrongBranch).isEmpty())
        val next = listOf(user, cancelled, UIMessage.user("Next"))
        val nextTx = RpPresetMacroTransaction(saved, next, null, null, false)
        prepare(saved, nextTx, next, "1", "2")
    }

    @Test
    fun sequenceFinalAndDuplexQueuedSuffixCommitAtActualReplyPrefix() {
        val user = UIMessage.user("Start")
        val tx = RpPresetMacroTransaction(fresh, listOf(user), null, null, false)
        prepare(fresh, tx, listOf(user), "", "1")
        val first = UIMessage.assistant("First bubble")
        val last = UIMessage.assistant("Last bubble")
        // First scheduled bubble alone is not a Completed transaction; no state write.
        assertTrue(fresh.presetMacroState(listOf(user, first)).isEmpty())
        val sequence = tx.completedConfig(fresh, listOf(user, first, last), first.id, last.id)
        assertEquals("1", sequence.presetMacroState(listOf(user, first, last))["counter"])
        assertTrue(sequence.presetMacroState(listOf(user, first)).isEmpty())

        val queued = UIMessage.user("Queued during generation")
        val duplex = tx.completedConfig(fresh, listOf(user, first, queued), first.id, first.id)
        assertEquals("1", duplex.presetMacroState(listOf(user, first))["counter"])
        assertEquals("1", duplex.presetMacroState(listOf(user, first, queued))["counter"])
        assertEquals(fresh, tx.completedConfig(fresh, listOf(queued, first), first.id, first.id))
    }

    @Test
    fun variableTableCommandsAndMvuNamespaceAreDataOnly() {
        val mvu = Json.parseToJsonElement("""{"stat_data":{"score":9}}""").jsonObject
        val runtime = RpMacros(emptyList(), linkedSetOf(), mvu = mvu)
        assertEquals("false", runtime.resolve("hasvar x"))
        assertEquals("1", runtime.resolve("incvar::x"))
        assertEquals("true", runtime.resolve("varexists::x"))
        assertEquals("0", runtime.resolve("decvar x"))
        assertEquals("", runtime.resolve("deletevar::x"))
        assertEquals("false", runtime.resolve("hasvar::x"))
        assertEquals(emptyMap<String, String>(), runtime.snapshot())
        assertEquals("", runtime.resolve("setvar::stat_data.score::local"))
        assertNull(runtime.resolveMvu("getvar::stat_data.score", preferPresetLocal = true))
        assertEquals("local", runtime.resolve("getvar stat_data.score"))
        assertEquals("9", runtime.resolveMvu("get_message_variable::stat_data.score", preferPresetLocal = true))
        assertNull(runtime.resolve("setglobalvar::x::y"))
        assertNull(runtime.resolve("getglobalvar::x"))
    }

    @Test
    fun invalidCandidateAndPresetChangeNeverOverwriteCommittedState() {
        val user = UIMessage.user("Start")
        val tx = RpPresetMacroTransaction(fresh, listOf(user), null, null, false)
        prepare(fresh, tx, listOf(user), "", "1")
        val reply = UIMessage.assistant("Done")
        val history = listOf(user, reply)
        val saved = tx.completedConfig(fresh, history, reply.id, reply.id)
        assertEquals("1", saved.presetMacroState(history)["counter"])
        val invalid = RpPresetMacroTransaction(saved, history, reply.id, null, false)
        invalid.stage(mapOf("oversize" to "a".repeat(65537)))
        assertEquals(saved, invalid.completedConfig(saved, history, reply.id, reply.id))
        val other = saved.copy(profile = RpProfile(character = "Other"))
        assertEquals(other, tx.completedConfig(other, history, reply.id, reply.id))
    }

    @Test
    fun independentRegenerationsDrawNewSeedsButPickStaysStable() {
        val user = UIMessage.user("Same ID and story")
        val history = listOf(user)
        val first = RpPresetMacroTransaction(fresh, history, null, null, false)
        val second = RpPresetMacroTransaction(fresh, history, null, null, false)
        assertNotEquals(first.seed, second.seed)
        val a = RpMacros(history, linkedSetOf(), seed = first.seed, pickSeed = 42)
        val b = RpMacros(history, linkedSetOf(), seed = second.seed, pickSeed = 42)
        assertEquals(a.resolve("pick::red::blue::green"), b.resolve("pick::red::blue::green"))
        val expectedA = kotlin.random.Random(first.seed)
        val expectedB = kotlin.random.Random(second.seed)
        repeat(6) {
            assertEquals(expectedA.nextInt(1, 10001).toString(), a.resolve("roll::1d10000"))
            assertEquals(expectedB.nextInt(1, 10001).toString(), b.resolve("roll::1d10000"))
        }
        val retryA = RpMacros(history, linkedSetOf(), seed = first.seed, pickSeed = 42)
        assertEquals(kotlin.random.Random(first.seed).nextInt(1, 10001).toString(), retryA.resolve("roll::1d10000"))
        first.stage(null) // Random-only presets still retain the logical seed on approval resume.
        val pending = UIMessage.assistant("Tool approval").copy(rpPresetMacroPending = first.pending())
        val resumed = RpPresetMacroTransaction(fresh, history + pending, pending.id, null, true)
        assertEquals(first.seed, resumed.seed)
        assertTrue(fresh.extensions.presetMacroCheckpoints.isEmpty())
    }

    @Test
    fun randomLegacyListFormsRemainDataOnly() {
        val m = RpMacros(emptyList(), linkedSetOf(), seed = 7)
        assertEquals("one", m.resolve("random:one"))
        assertEquals("a,b", m.resolve("random a\\,b"))
        assertTrue(m.resolve("random:left::right") in setOf("left", "right"))
        assertTrue(m.resolve("pick left,right") in setOf("left", "right"))
    }

    @Test
    fun unchangedLargeVariablesDoNotDuplicateSnapshots() {
        val history = listOf(UIMessage.user("Input"), UIMessage.assistant("Output"))
        val value = mapOf("long" to "x".repeat(50000))
        val first = fresh.withPresetMacroCheckpoint(history, fresh.presetMacroKey(), value)
        val later = history + UIMessage.user("Next") + UIMessage.assistant("Done")
        val unchanged = first.withPresetMacroCheckpoint(later, fresh.presetMacroKey(), value)
        assertEquals(1, unchanged.extensions.presetMacroCheckpoints.size)
        assertEquals(value, unchanged.presetMacroState(later))
    }

    @Test
    fun deletingAllVariablesCommitsAnEmptySnapshotNotTheOlderMap() {
        val user = UIMessage.user("First")
        val reply = UIMessage.assistant("Done")
        val prefix = listOf(user, reply)
        val saved = fresh.withPresetMacroCheckpoint(prefix, fresh.presetMacroKey(), mapOf("counter" to "7"))
        val later = prefix + UIMessage.user("Delete")
        val tx = RpPresetMacroTransaction(saved, later, null, null, false)
        val runtime = RpMacros(later, linkedSetOf(), initial = tx.baseline)
        assertEquals("", runtime.resolve("deletevar counter"))
        assertEquals(emptyMap<String, String>(), runtime.snapshot())
        tx.stage(runtime.snapshot())
        val final = UIMessage.assistant("Removed")
        val full = later + final
        val cleared = tx.completedConfig(saved, full, final.id, final.id)
        assertTrue(cleared.presetMacroState(full).isEmpty())
        assertEquals("7", cleared.presetMacroState(prefix)["counter"])
    }
}
