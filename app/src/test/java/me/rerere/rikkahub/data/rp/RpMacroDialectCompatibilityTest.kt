package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

/** Authored synthetic fixtures through normal preset preflight and assembly. */
class RpMacroDialectCompatibilityTest {
    private fun config(body: String, profile: RpProfile = RpProfile(user = "Amy", character = "Guide")): RpConfig {
        val json = buildJsonObject {
            put("prompts", buildJsonArray {
                add(buildJsonObject {
                    put("identifier", "fixture")
                    put("content", body)
                    put("enabled", true)
                })
                add(buildJsonObject {
                    put("identifier", "chatHistory")
                    put("marker", true)
                    put("enabled", true)
                })
            })
        }
        return RpConfig(enabled = true, preset = RpImportPreflight.preset(json.toString()).first, profile = profile)
    }
    private fun assemble(body: String, history: List<UIMessage> = emptyList(), profile: RpProfile = RpProfile(user = "Amy", character = "Guide")) =
        RpAssembler.assemble(config(body, profile), history)

    @Test
    fun nestedArgumentsAreTypedAndNeverReparseReturnedData() {
        val literal = "{{setvar::injected::bad}}"
        val result = assemble("{{setvar::value::{{user}}}}Value={{getvar::value}}|{{hasvar::injected}}",
            profile = RpProfile(user = literal))
        assertEquals("Value=$literal|false", result.messages.first().toText())
        assertEquals(mapOf("value" to literal), result.presetMacroValues)
        val separator = assemble("{{setvar::{{user}}::a::b}}{{getvar::{{user}}}}", profile = RpProfile(user = "name::with::separator"))
        assertEquals("a::b", separator.messages.first().toText())
        assertEquals(mapOf("name::with::separator" to "a::b"), separator.presetMacroValues)
    }

    @Test
    fun conditionsEvaluateOnlySelectedBranchIncludingNestedScopes() {
        val result = assemble("""
            {{setvar::x::0}}{{if {{.x == 0}}}}A{{if !{{hasvar::y}}}}B{{else}}{{setvar::bad::1}}{{/if}}{{else}}{{setvar::bad::2}}{{/if}}|{{hasvar::bad}}
            {{if false::{{setvar::bad::3}}{{else}}safe}}|{{hasvar::bad}}
        """.trimIndent())
        assertEquals("AB|false\nsafe|false", result.messages.first().toText())
        assertEquals(mapOf("x" to "0"), result.presetMacroValues)
    }

    @Test
    fun scopedSetReverseAndTrimUseSharedNativeTable() {
        val result = assemble("{{setvar name}} hello {{user}} {{/setvar}}|{{getvar name}}|{{reverse}}abc{{/reverse}}|{{trim}}  tidy  {{/trim}}")
        assertEquals("|hello Amy|cba|tidy", result.messages.first().toText())
        assertEquals(mapOf("name" to "hello Amy"), result.presetMacroValues)
    }

    @Test
    fun localShorthandHasLazyAssignmentAndComparisons() {
        val result = assemble("{{.x ??= 3}}|{{.x += 2}}|{{.x++}}|{{.x >= 6}}|{{.x || {{setvar::bad::1}}}}|{{hasvar bad}}|{{.x -= 2}}{{.x}}")
        assertEquals("3||6|true|6|false|4", result.messages.first().toText())
        assertEquals(mapOf("x" to "4"), result.presetMacroValues)
    }

    @Test
    fun objectsArraysAndLiteralJsonBracesUseBoundedDataOperations() {
        val result = assemble("""{{setvar::obj::{"a":"old"}}}{{setvarkey::obj::a::{{user}}}}{{getvarkey::obj::a}}|{{setvarkey::arr::2::tail}}{{getvarkey::arr::0}}|{{getvarindex::arr::2}}{{addvar::arr::next}}""")
        assertEquals("Amy||tail", result.messages.first().toText())
        val values = requireNotNull(result.presetMacroValues)
        assertEquals("Amy", Json.parseToJsonElement(values.getValue("obj")).jsonObject["a"]?.jsonPrimitive?.content)
        assertEquals(listOf(JsonNull, JsonNull, JsonPrimitive("tail"), JsonPrimitive("next")),
            Json.parseToJsonElement(values.getValue("arr")).jsonArray)
    }

    @Test
    fun unknownAndUnapprovedGlobalScopesCannotRunNestedMutators() {
        val body = "{{setglobalvar::g::{{setvar::bad::1}}}}|{{\$g ??= {{setvar::bad::2}}}}|" +
            "{{if \$g}}{{setvar::bad::3}}{{/if}}|{{unknown}}xx{{setvar::bad::4}}{{/unknown}}|{{hasvar bad}}"
        val result = assemble(body)
        assertTrue(result.messages.first().toText().contains("{{setglobalvar::g::"))
        assertTrue(result.messages.first().toText().contains("{{unknown}}xx"))
        assertTrue(result.messages.first().toText().endsWith("|false"))
        assertNull(result.presetMacroValues)
        assertTrue(result.warnings.any { it.contains("全局宏") })
    }

    @Test
    fun fullSelectedHistoryAndRealIdentityTimeContext() {
        val full = listOf(UIMessage.user("Earlier"), UIMessage.assistant("Answer"), UIMessage.user("Recent"))
        val rp = config("{{user}}/{{charDescription}}/{{model}}/{{lastMessageId}}/{{firstIncludedMessageId}}/{{allChatRange}}/{{lastCharMessage}}/{{currentSwipeId}}/{{datetimeformat::YYYY-MM-DD}}",
            RpProfile(user = "Amy", character = "Guide", description = "Description")).copy(
            macroModelName = "model-test", macroSwipeIndex = 2, macroClockMillis = 0L,
        )
        val r = RpAssembler.assemble(rp, listOf(full.last()), mvuHistory = full)
        val day = java.time.Instant.ofEpochMilli(0L).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        assertEquals("Amy/Description/model-test/2/2/0-2/Answer/2/$day", r.messages.first().toText())
    }

    @Test
    fun inheritedOriginalIsLazyInsideConditionalAndPermissionRemainsExplicit() {
        val source = buildJsonObject { put("system_prompt", "{{if true}}Card {{original}}{{/if}}") }
        val card = RpCharacterCard("v2", RpProfile(), source = source)
        val imported = RpImportPreflight.preset("""{"prompts":[{"identifier":"main","enabled":true,"content":"Base {{setvar::x::yes}}"}]}""").first
        val rp = RpConfig(enabled = true, preset = imported, card = card)
        val off = RpAssembler.assemble(rp, emptyList())
        assertEquals("Base ", off.messages.first().toText())
        val on = RpAssembler.assemble(rp.copy(useCardSystemPrompt = true), emptyList())
        assertEquals("Card Base", on.messages.first().toText())
        assertEquals(mapOf("x" to "yes"), on.presetMacroValues)
    }

    @Test
    fun largeExplicitPresetRemainsIntactAndUnclosedConditionalIsInert() {
        val body = "a".repeat(150000) + "{{if true}}END{{/if}}"
        assertEquals("a".repeat(150000) + "END", assemble(body).messages.first().toText())
        val malformed = "{{if true}}before {{setvar::bad::1}}"
        val result = assemble(malformed)
        assertEquals(malformed, result.messages.first().toText())
        assertNull(result.presetMacroValues)
        assertTrue(result.warnings.any { it.contains("未闭合") })
    }

    @Test
    fun directlySelectedCardMarkerCanUseNativeLocalMacrosWithoutReparsingFieldValues() {
        val card = RpCharacterCard("v2", RpProfile(character = "Guide",
            description = "{{setvar::theme::forest}}Theme={{getvar::theme}}"), source = JsonObject(emptyMap()))
        val selected = RpConfig(enabled = true, preset = basicRpPreset()).withCard(card)
        val response = RpAssembler.assemble(selected, emptyList())
        assertTrue(response.messages.any { it.toText() == "Theme=forest" })
        assertEquals(mapOf("theme" to "forest"), response.presetMacroValues)
        val indirect = RpAssembler.assemble(config("{{description}}", card.profile), emptyList())
        assertTrue(indirect.messages.first().toText().contains("{{setvar::theme::forest}}"))
        assertNull(indirect.presetMacroValues)
    }

    @Test
    fun commentScopedControlTokensNeverCloseOrSelectOuterCondition() {
        val body = "{{if true}}A{{//}}literal {{else}}{{/if}}{{setvar::bad::1}}{{///}}B{{else}}{{setvar::bad::2}}{{/if}}|{{hasvar::bad}}"
        val result = assemble(body)
        assertEquals("AB|false", result.messages.first().toText())
        assertNull(result.presetMacroValues)
    }
}
