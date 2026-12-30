package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

/** Minimal authored inputs, never exported user presentations. */
class RpPresetCompatibilityTest {
    private fun preset(entries: List<RpEntry>) = RpPreset(
        entries, listOf(RpOrder("test", entries.map { RpOrderItem(it.identifier, true) })),
        "test", JsonObject(emptyMap())
    )

    @Test
    fun shortHistoryKeepsDepthOrderingAndNeverCrossesCheckpoint() {
        val entries = listOf(
            RpEntry("intro", "intro", content = "Intro"),
            RpEntry("near", "near", content = "Near", position = 1, depth = 1),
            RpEntry("middle", "middle", content = "Middle", position = 1, depth = 3),
            RpEntry("far", "far", content = "Far", position = 1, depth = 4),
            RpEntry("chatHistory", "history", marker = true),
        )
        val history = UIMessage.user("Previous")
        val config = RpConfig(enabled = true, preset = preset(entries))
        val short = RpAssembler.assemble(config, listOf(history))
        assertEquals(listOf("Intro", "Far", "Middle", "Near", "Previous"), short.messages.map { it.toText() })
        assertEquals(1, short.messages.count { it.id == history.id })
        val empty = RpAssembler.assemble(config, emptyList())
        assertEquals(listOf("Intro", "Far", "Middle", "Near"), empty.messages.map { it.toText() })
        // Non-dialogue boundary has the same protective effect as tool/checkpoint tail barrier.
        val boundary = UIMessage.system("Summary")
        val bounded = RpAssembler.assemble(config, listOf(boundary, history))
        assertEquals(listOf("Intro", "Summary", "Near", "Previous"), bounded.messages.map { it.toText() })
    }

    @Test
    fun embeddedDisplayCardsRetainSafeDetailsAndDoNotChangeRequest() {
        val source = Json.parseToJsonElement("""
          {"extensions":{"regex_scripts":[
            {"scriptName":"Card","findRegex":"/<panel>(.*?)<\/panel>/s","replaceString":"<style>.shell{color:#abc;border-radius:12px}.shell summary{font-weight:bold}</style><details class='shell' open><summary>Title</summary><div style='padding:8px'>$1</div></details>","placement":[2],"markdownOnly":true,"promptOnly":false,"disabled":false,"runOnEdit":true},
            {"scriptName":"Request","findRegex":"/<panel>.*?<\/panel>/gs","replaceString":"","placement":[2],"markdownOnly":false,"promptOnly":true,"disabled":false,"runOnEdit":true}
          ]}}
        """.trimIndent()).jsonObject
        val ext = RpExtensions().withPresetCards(source)
        assertEquals(1, ext.rules.size)
        assertTrue(ext.rulesEnabled)
        val raw = "<panel><script>hello</script></panel>"
        val config = RpConfig(enabled = true, extensions = ext)
        val result = RpExtensionEngine.view(config, raw)
        val match = Regex("~~~rp-static-html\n([^\n]+)\n~~~").find(result.text)!!
        val card = RpStaticBeauty.decode(match.groupValues[1])
        assertTrue(card.contains("details"))
        assertTrue(card.contains("summary"))
        assertTrue(card.contains("border-radius:12px"))
        assertTrue(card.contains("padding:8px"))
        assertTrue(card.contains("&lt;script&gt;hello&lt;/script&gt;"))
        assertFalse(card.contains("<script>"))
        assertTrue(result.warnings.isEmpty())
        val history = listOf(UIMessage(role=MessageRole.ASSISTANT, parts=listOf(me.rerere.ai.ui.UIMessagePart.Text(raw))))
        assertEquals(history, RpExtensionEngine.request(config,history,mutableSetOf()))
        assertEquals(ext.rules, ext.withPresetCards(source).rules)
        val paused = ext.copy(rulesEnabled = false, rules = ext.rules.map { it.copy(enabled = false) })
        val reapplied = paused.withPresetCards(source)
        assertFalse(reapplied.rulesEnabled)
        assertEquals(paused.rules, reapplied.rules)
        val explicitlyHidden = RpExtensions(visualRulesEnabled = false).withPresetCards(source)
        assertFalse(explicitlyHidden.visualRulesEnabled)
        assertFalse(explicitlyHidden.rulesEnabled)
    }

    @Test
    fun presetCanForbidCardPromptOverrideEvenInOldSnapshot() {
        val imported = RpImporter.importPreset("""{"prompts":[{"identifier":"main","content":"Original","enabled":true,"forbid_overrides":true},{"identifier":"chatHistory","marker":true,"enabled":true}]}""")
        val card = RpCharacterCard("v2", RpProfile(),source=Json.parseToJsonElement("""{"system_prompt":"Override"}""").jsonObject)
        for (value in listOf(imported, imported.copy(entries=imported.entries.map{it.copy(forbidOverrides=false)}))) {
            val assembled = RpAssembler.assemble(RpConfig(enabled=true,preset=value,card=card,useCardSystemPrompt=true),emptyList())
            assertTrue(assembled.messages.any{it.toText()=="Original"})
            assertFalse(assembled.messages.any{it.toText()=="Override"})
        }
    }

    @Test
    fun presetCommentsAndBoundedDiceUseNormalImportAndAssemblyPath() {
        val (imported, _) = RpImportPreflight.preset("""
            {"prompts":[
              {"identifier":"safe","enabled":true,"content":"{{setvar::v::safe}}Visible{{// private {{setvar::v::bad}}}} | {{getvar::v}} | {{roll:1d1+2}} | {{roll::1}} | {{roll 1d1-2}} | {{未知模板}}"},
              {"identifier":"scoped","enabled":true,"content":"Left{{//}}discard {{setvar::v::bad}}{{//}}inner{{///}}{{///}}Right {{getvar::v}}"},
              {"identifier":"bad","enabled":true,"content":"Before {{// unfinished {{setvar::v::bad}}"},
              {"identifier":"fusion","enabled":true,"content":"{{set{{// do not fuse}}var::v::bad}}"},
              {"identifier":"tail","enabled":true,"content":"After {{getvar::v}}"},
              {"identifier":"chatHistory","marker":true,"enabled":true}
            ]}
        """.trimIndent())
        val result = RpAssembler.assemble(RpConfig(enabled = true, preset = imported), emptyList())
        assertEquals("Visible | safe | 3 | 1 | -1 | {{未知模板}}", result.messages[0].toText())
        assertEquals("LeftRight safe", result.messages[1].toText())
        assertEquals("Before {{// unfinished {{setvar::v::bad}}", result.messages[2].toText())
        assertEquals("{{setvar::v::bad}}", result.messages[3].toText())
        assertEquals("After safe", result.messages[4].toText())
        assertTrue(result.warnings.any { it.contains("未闭合") })
        assertTrue(result.warnings.any { it.contains("未识别的模板标记") })
        assertFalse(result.warnings.any { it.contains("未支持的宏") })
        val diagnostics = RpAssembler.diagnostics(imported)
        assertFalse(diagnostics.any { it.contains("未支持宏") })
        assertTrue(diagnostics.any { it.contains("未识别模板标记") })
    }

    @Test
    fun diceGrammarRejectsUnsupportedExpressionAndKeepsOriginal() {
        val (imported, _) = RpImportPreflight.preset("""
            {"prompts":[{"identifier":"bad","enabled":true,"content":"{{roll::1d1*2}} {{roll::1d0}} {{roll::101d1}}"}]}
        """.trimIndent())
        val result = RpAssembler.assemble(RpConfig(enabled = true, preset = imported), emptyList())
        assertEquals("{{roll::1d1*2}} {{roll::1d0}} {{roll::101d1}}", result.messages.single().toText())
        assertTrue(result.warnings.any { it.contains("未支持的宏") })
    }

    @Test
    fun wrongFieldTypesDoNotBecomeBlankOrEnabledPromptSilently() {
        val badRows = listOf(
            """{"identifier":123,"content":"wrong"}""",
            """{"identifier":"x","content":{"unexpected":"resource"}}""",
            """{"identifier":"x","role":["assistant"]}""",
            """{"identifier":"x","enabled":"false"}""",
            """{"identifier":"x","injection_depth":"4"}"""
        )
        for (row in badRows) {
            assertTrue(runCatching { RpImportPreflight.preset("""{"prompts":[$row]}""") }.isFailure)
        }
        val (disabled, _) = RpImportPreflight.preset("""
            {"prompts":[{"identifier":"x","content":"Valid"}],
             "prompt_order":[{"character_id":100001,"order":[{"identifier":"x","enabled":false}]}]}
        """.trimIndent())
        assertEquals("100001", disabled.selectedOrder)
        assertTrue(disabled.importWarnings.any { it.contains("没有启用且存在") })
    }
}
