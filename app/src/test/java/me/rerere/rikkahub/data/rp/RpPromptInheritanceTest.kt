package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RpPromptInheritanceTest {
    private val input = UIMessage.user("turn")
    private val history = """{"identifier":"chatHistory","marker":true,"enabled":true}"""

    private fun config(rows: String, phi: String = "P[{{original}}]", system: String = ""): RpConfig {
        val card = RpCardImporter.importCard("""{"spec":"chara_card_v2","spec_version":"2.0","data":{
            "name":"Guide","system_prompt":"$system","post_history_instructions":"$phi"}}""".toByteArray())
        val preset = RpImporter.importPreset("""{"prompts":[$rows]}""")
        return RpConfig(true, preset, RpProfile(user = "Player")).withCard(card)
            .copy(useCardSystemPrompt = system.isNotEmpty(), useCardPostHistoryInstructions = true)
    }

    private suspend fun request(config: RpConfig) = assembleRpRequest(config, listOf(input))

    @Test
    fun bothFieldsInheritEditedSlotsOnceAfterRestoreWithDepthAndRoles() = runBlocking {
        val cfg = config("""
            {"identifier":"main","enabled":true,"content":"base {{char}}"},
            $history,
            {"identifier":"near","enabled":true,"role":"assistant","injection_position":1,"injection_depth":0,"content":"near"},
            {"identifier":"jailbreak","enabled":true,"content":"old"}
        """, system = "S[{{Original}}]")
        val preset = checkNotNull(cfg.preset)
        val edited = cfg.copy(preset = preset.copy(entries = preset.entries.map {
            if (it.identifier == "jailbreak") it.copy(content = "{{//hidden}}end {{user}}") else it
        }))
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(edited))
        for (enabled in listOf(false, true, false, true)) {
            val result = request(restored.copy(useCardPostHistoryInstructions = enabled))
            val end = if (enabled) "P[end Player]" else "end Player"
            assertEquals(listOf("S[base Guide]", "turn", "near", end), result.messages.map { it.toText() })
            assertEquals(listOf(MessageRole.SYSTEM, MessageRole.USER, MessageRole.ASSISTANT, MessageRole.SYSTEM),
                result.messages.map { it.role })
            assertEquals(1, result.messages.count { it.id == input.id })
            assertEquals(if (enabled) 1 else 0, result.sources.count { "后置指令" in it })
        }
    }

    @Test
    fun missingOrLateHistoryStillPrecedesCardSuffix() = runBlocking {
        val phi = """{"identifier":"jailbreak","enabled":true,"content":"base"}"""
        for (rows in listOf(phi, "$phi,$history")) {
            assertEquals(listOf("turn", "P[base]"), request(config(rows)).messages.map { it.toText() })
        }
    }

    @Test
    fun disabledDanglingReferenceAndLegacyForbidCannotAppend() = runBlocking {
        val cfg = config("""$history,{"identifier":"jailbreak","enabled":true,"content":"base","forbid_overrides":true}""")
        val preset = checkNotNull(cfg.preset)
        val old = preset.copy(entries = preset.entries.map { it.copy(forbidOverrides = false) })
        assertEquals(listOf("turn", "base"), request(cfg.copy(preset = old)).messages.map { it.toText() })
        val dangling = RpImporter.importPreset("""{"prompts":[$history],"prompt_order":[{"order":[
            {"identifier":"chatHistory","enabled":true},{"identifier":"jailbreak","enabled":false}]}]}""")
        val blocked = request(cfg.copy(preset = dangling))
        assertEquals(listOf(input), blocked.messages)
        assertTrue(blocked.warnings.any { "缺少定义" in it })
    }

    @Test
    fun absentOriginalHasNoLiteralOrEmptyMessageAndDoesNotReparseData() = runBlocking {
        val absent = request(config(history, "{{original}}"))
        assertEquals(listOf(input), absent.messages)
        assertTrue(absent.warnings.any { "没有可继承" in it })
        val cfg = config("""$history,{"identifier":"jailbreak","enabled":true,"content":"{{user}}"}""")
        val literal = request(cfg.copy(profile = RpProfile(user = "{{original}} {{char}}")))
        assertEquals("P[{{original}} {{char}}]", literal.messages.last().toText())
    }

    @Test
    fun repeatedOriginalAndOverflowFallbackEvaluatePresetOnce() = runBlocking {
        val rows = """$history,
            {"identifier":"jailbreak","enabled":true,"content":"{{addvar::n::1}}base{{getvar::n}}"},
            {"identifier":"after","enabled":true,"content":"seen{{getvar::n}}"}"""
        val cfg = config(rows, "{{original}}/{{original}}")
        assertEquals(listOf("turn", "base1/base1", "seen1"), request(cfg).messages.map { it.toText() })
        val overflow = config(rows, "{{original}}{{description}}").copy(profile = RpProfile(description = "x".repeat(32000)))
        val result = request(overflow)
        assertEquals(listOf("turn", "base1", "seen1"), result.messages.map { it.toText() })
        assertTrue(result.warnings.any { "32000" in it })
        assertEquals("seen", request(config(rows, "replace")).messages.last().toText())
    }

    @Test
    fun activeCountsAndWarningsFollowSelectedOrderAcrossSwitches() = runBlocking {
        val rows = (1..35).joinToString(",") { """{"identifier":"p$it","name":"same","content":"v$it"}""" }
        fun order(id: Int, total: Int, enabled: Int): String {
            val refs = (1..total).joinToString(",") { """{"identifier":"p$it","enabled":${it <= enabled}}""" }
            return """{"character_id":$id,"order":[$refs]}"""
        }
        val orders = listOf(order(100001, 18, 0), order(2, 19, 1), order(3, 35, 26)).joinToString(",")
        val preset = RpImporter.importPreset("""{"prompts":[$rows],"prompt_order":[$orders]}""")
        assertEquals("100001", preset.selectedOrder)
        for ((id, count) in listOf("100001" to 0, "2" to 1, "3" to 26, "100001" to 0)) {
            val result = request(RpConfig(true, preset.copy(selectedOrder = id)))
            assertEquals((1..count).map { "v$it" } + "turn", result.messages.map { it.toText() })
            assertEquals(count == 0, result.warnings.any { "没有启用且存在" in it })
        }
    }

    @Test
    fun seededInheritanceReplaysTheSameDrawWithoutConsumingAnExtraDraw() = runBlocking {
        val rows = """$history,{"identifier":"jailbreak","enabled":true,"content":"{{roll:10000}}"},
            {"identifier":"next","enabled":true,"content":"{{random::a::b}}"}"""
        val cfg = config(rows, "{{original}}/{{original}}").copy(macroSeed = 207)
        val base = request(cfg.copy(useCardPostHistoryInstructions = false)).messages.map { it.toText() }
        assertTrue(base[1].toInt() in 1..10000)
        repeat(2) {
            assertEquals(listOf("turn", "${base[1]}/${base[1]}", base[2]), request(cfg).messages.map { it.toText() })
        }
    }

    @Test
    fun worldSuffixLimitIsVisibleWithoutExposingSkippedText() = runBlocking {
        val book = RpWorld("test", listOf(WorldRow("row", "hit", listOf("needle"), false, true, false)))
        val cfg = RpConfig(true, world = book)
        val complete = assembleRpRequest(cfg, listOf(UIMessage.user("needle" + "x".repeat(4096))))
        assertTrue(complete.messages.any { it.toText() == "hit" })
        val result = assembleRpRequest(cfg, listOf(UIMessage.user("needle" + "x".repeat(131072))))
        assertFalse(result.messages.any { it.toText() == "hit" })
        assertTrue(result.warnings.any { "131072" in it })
        assertFalse(result.warnings.any { "needle" in it })
        val next = assembleRpRequest(cfg, List(63) { UIMessage.user("x") } + UIMessage.user("needle"))
        assertTrue(next.warnings.any { "64 条对白" in it })
        assertEquals(1, next.messages.count { it.toText() == "hit" })
    }
}
