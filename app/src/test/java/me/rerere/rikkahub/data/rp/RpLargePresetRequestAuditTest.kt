package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

/** Synthetic input: exercise the normal sources and actual request/display paths, not private presets. */
class RpLargePresetRequestAuditTest {
    private fun rule(name: String, expression: String, replacement: String,
                     enabled: Boolean = true, request: Boolean = false) = buildJsonObject {
        put("scriptName", name)
        put("findRegex", expression)
        put("replaceString", replacement)
        putJsonArray("placement") { add(JsonPrimitive(2)) }
        put("markdownOnly", !request)
        put("promptOnly", request)
        put("disabled", !enabled)
    }

    private fun source(rows: List<JsonObject>) = buildJsonObject {
        putJsonObject("extensions") { put("regex_scripts", JsonArray(rows)) }
    }

    @Test
    fun cardAndPresetExposeMoreThanOneSourceBudgetWithoutChangingTheRequest() = runBlocking {
        val preset = source((0 until 55).map { rule("preset-$it", "/P${it}X/g", "preset:$it") })
        val card = source((0 until 20).map { rule("card-$it", "/C${it}X/g", "card:$it") } +
            rule("explicit-only", "/SECRET/g", "changed", request = true))
        val raw = ((0 until 55).map { "P${it}X" } + (0 until 20).map { "C${it}X" }).joinToString(" ")
        val expected = ((0 until 55).map { "preset:$it" } + (0 until 20).map { "card:$it" }).joinToString(" ")
        for (extensions in listOf(RpExtensions().withPresetCards(preset).withPresetCards(card, "card"),
            RpExtensions().withPresetCards(card, "card").withPresetCards(preset))) {
            assertEquals(75, extensions.rules.size)
            assertFalse(extensions.rules.any { it.request })
            assertTrue(extensions.ruleImportIssues.any { it.contains("请求规则") })
            assertFalse(extensions.ruleImportIssues.any { it.contains("未加入") })
            val config = RpConfig(enabled = true, extensions = extensions)
            val actual = RpExtensionEngine.viewCompatible(config, raw)
            assertEquals(expected, actual.text)
            assertTrue(actual.warnings.toString(), actual.warnings.isEmpty())
            val msg = UIMessage.assistant(raw + " SECRET")
            val request = assembleRpRequest(config, listOf(msg))
            assertEquals(msg.toText(), request.messages.single { it.id == msg.id }.toText())
        }
    }

    @Test
    fun reapplyingSourceRestoresSourceOrderAndKeepsExistingConsent() {
        val preset = source(listOf(rule("first", "/A/g", "B"), rule("optout", "/D/g", "E")))
        val card = source(listOf(rule("second", "/B/g", "C")))
        val both = RpExtensions().withPresetCards(preset).withPresetCards(card, "card")
        val paused = both.copy(rules = both.rules.map { if (it.name == "optout") it.copy(enabled = false) else it })
        val reapplied = paused.withPresetCards(preset)
        assertEquals(listOf("first", "optout", "second"), reapplied.rules.map { it.name })
        assertFalse(reapplied.rules[1].enabled)
        assertEquals("C D", RpExtensionEngine.view(RpConfig(enabled = true, extensions = reapplied), "A D").text)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(RpConfig(enabled = true, extensions = reapplied)))
        assertEquals("C D", RpExtensionEngine.view(restored, "A D").text)
    }

    @Test
    fun aggregateOverflowIsNamedAndNeverRemovesRetainedRules() {
        val retained = (0 until 120).map { RpRule("existing-$it", "E${it}X", "old") }
        val old = RpExtensions(rules = retained, rulesEnabled = true)
        val incoming = source((0 until 12).map { rule("new-$it", "/N${it}X/g", "new") })
        val next = old.withPresetCards(incoming)
        assertEquals(retained, next.rules.take(retained.size))
        assertEquals(128, next.rules.size)
        assertEquals((0 until 8).map { "new-$it" }, next.rules.drop(120).map { it.name })
        for (i in 8 until 12) assertTrue(next.ruleImportIssues.any { it.contains("未加入：new-$i") })
        assertEquals(12, incoming["extensions"]!!.jsonObject["regex_scripts"]!!.jsonArray.size)
        assertFalse(RpRegexLimits.canAppend(retained, next.rules.drop(120) + next.rules.last()))
        val requestRules = List(64) { RpRule("request-$it", "x", "y", display = false, request = true) }
        assertFalse(RpRegexLimits.canAppend(requestRules, listOf(requestRules.first())))
        assertTrue(RpRegexLimits.canAppend(requestRules, listOf(RpRule("display", "x", "y"))))
        val oversized = RpConfig(enabled = true, extensions = RpExtensions(rulesEnabled = true,
            rules = requestRules + RpRule("overflow", "x", "z", display = false, request = true)))
        assertTrue(runCatching { RpExtensionEngine.request(oversized, listOf(UIMessage.assistant("x")), linkedSetOf()) }.isFailure)
    }

    @Test
    fun duplicateSourceRulesAreReportedAndDoNotRunTwice() {
        val shared = rule("shared", "/a/g", "aa")
        val source = source(listOf(shared))
        val ext = RpExtensions().withPresetCards(source).withPresetCards(source, "card")
        assertEquals(1, ext.rules.size)
        assertTrue(ext.ruleImportIssues.any { it.contains("重复规则：shared") })
        assertEquals("aa", RpExtensionEngine.view(RpConfig(enabled = true, extensions = ext), "a").text)
    }

    @Test
    fun regularRequestBudgetFailureNeverProducesPartiallyFilteredOutput() = runBlocking {
        for ((rule, raw) in listOf(
            RpRule("broken", "[", "safe", display = false, request = true) to "private synthetic text",
            RpRule("too-long", "x", "safe", display = false, request = true) to "x".repeat(65537),
            RpRule("too-many-matches", "x", "safe", display = false, request = true) to "x".repeat(513)
        )) {
            val config = RpConfig(enabled = true, extensions = RpExtensions(rulesEnabled = true, rules = listOf(rule)))
            val history = listOf(UIMessage.assistant(raw))
            val failure = checkNotNull(runCatching { assembleRpRequest(config, history) }.exceptionOrNull()) { rule.name }
            assertTrue(failure.message.orEmpty().contains(rule.name))
            assertTrue(failure.message.orEmpty().contains("未发送"))
            assertEquals(raw, history.single().toText())
            assertEquals(rule, config.extensions.rules.single())
        }
    }

    @Test
    fun invalidRestoredRuleIsReportedByTheEditorInsteadOfCrashingTheReport() {
        val rule = RpRule("broken-restored", "[", "safe", display = false, request = true)
        val config = RpConfig(enabled = true, extensions = RpExtensions(rulesEnabled = true, rules = listOf(rule)))
        val warnings = RpAssembler.compatibilityReportWarnings(config)
        assertTrue(warnings.any { it.contains("broken-restored") && it.contains("未发送") })
        assertEquals(rule, config.extensions.rules.single())
    }

    private fun largePreset() = buildJsonObject {
        putJsonArray("prompts") {
            repeat(464) { i -> addJsonObject {
                put("identifier", "entry-$i")
                put("name", "Synthetic entry $i")
                put("role", when(i) { 0 -> "user"; 1 -> "assistant"; else -> "system" })
                put("content", when (i) {
                    0 -> "entry-0=" + "A".repeat(100000)
                    1 -> "{{setvar::counter::7}}entry-1"
                    2 -> "entry-2={{getvar::counter}}"
                    else -> "entry-$i"
                })
                put("enabled", false) // the selected order, not this metadata, must govern.
                putJsonArray("injection_trigger") { if (i == 116) add(JsonPrimitive("continue")) }
                put("synthetic_plugin_metadata", "retained-$i")
            } }
        }
        putJsonArray("prompt_order") {
            addJsonObject {
                put("character_id", 100000)
                putJsonArray("order") {
                    for (i in listOf(463, 1, 2)) addJsonObject {
                        put("identifier", "entry-$i"); put("enabled", true)
                    }
                }
            }
            addJsonObject {
                put("character_id", 100001)
                putJsonArray("order") {
                    repeat(454) { i -> addJsonObject {
                        put("identifier", "entry-$i"); put("enabled", i < 117)
                    } }
                }
            }
        }
        putJsonObject("extensions") {
            putJsonObject("synthetic_plugin") { put("option", true) }
        }
    }

    @Test
    fun selectedLargePresetOrderControlsActualAssembledRequestAndSurvivesRestore() = runBlocking {
        val (preset, _) = largePreset().toString().encodeToByteArray().inputStream().use { RpImportPreflight.preset(it) }
        assertEquals(464, preset.entries.size)
        assertEquals("100001", preset.selectedOrder)
        val order = preset.orders.single { it.id == "100001" }
        assertEquals(454, order.items.size)
        assertEquals(117, order.items.count { it.enabled })
        assertTrue(preset.importWarnings.first().contains("包含非空 injection_trigger"))
        assertTrue(preset.importWarnings.any { it.contains("entry-116") && it.contains("尚未实现") })
        val history = listOf(UIMessage.user("actual story"), UIMessage.assistant("actual reply"))
        val config = RpConfig(enabled = true, preset = preset)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(config))
        val result = assembleRpRequest(restored, history)
        // Unsupported non-empty trigger remains an explicit skip, not quietly applied.
        assertTrue(result.warnings.any { it.contains("Synthetic entry 116") && it.contains("触发器") })
        assertEquals((0 until 116).map { "entry-$it" }, result.messages.take(116).map { it.toText().substringBefore("=") })
        assertEquals(100008, result.messages[0].toText().length)
        assertEquals("entry-2=7", result.messages[2].toText())
        assertEquals(MessageRole.USER, result.messages[0].role)
        assertEquals(MessageRole.ASSISTANT, result.messages[1].role)
        assertEquals(MessageRole.SYSTEM, result.messages[2].role)
        assertEquals(history, result.messages.drop(116))
        assertEquals(JsonPrimitive(true), restored.preset!!.source["extensions"]!!.jsonObject["synthetic_plugin"]!!.jsonObject["option"])
        val switched = restored.copy(preset = restored.preset!!.copy(selectedOrder = "100000"))
        val alternate = assembleRpRequest(switched, history)
        assertEquals(listOf("entry-463", "entry-1", "entry-2=7"), alternate.messages.take(3).map { it.toText() })
        assertEquals(history, alternate.messages.drop(3))
    }
}
