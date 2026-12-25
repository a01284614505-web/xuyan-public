package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RpTavernScriptsTest {
    @Test
    fun officialSingleScriptPreservesMetadataButNeverEnablesOnImport() {
        val input = """
            {"type":"script","enabled":true,"id":"old-id","name":"示例","content":"eventOn('message_received', () => {})",
             "info":"作者备注","button":{"enabled":false,"buttons":[{"name":"开始","visible":true},{"name":"隐藏","visible":false}]},
             "data":{"counter":3,"nested":{"password":"hidden","safe":true}},"export_with":{"data":true,"button":false}}
        """.trimIndent()
        val result = RpTavernImporter.parse(input)
        val script = result.scripts.single()
        assertFalse(script.enabled)
        assertTrue(script.sourceEnabled)
        assertEquals("old-id", script.sourceId)
        assertNotEquals("old-id", script.id)
        assertEquals("示例", script.name)
        assertEquals("作者备注", script.info)
        assertEquals(2, script.buttons.size)
        assertFalse(script.buttonsEnabled)
        assertFalse(script.buttons.last().visible)
        assertEquals(JsonPrimitive(3), script.data["counter"])
        assertNull(script.data["nested"]!!.jsonObject["password"])
        assertTrue(result.warnings.any { it.contains("凭据") })
        assertFalse(script.exportButtons)
    }

    @Test
    fun folderAndLegacyFormatsPreserveGroupAndIndependentLocalIds() {
        val input = """
          [{"type":"folder","enabled":true,"id":"folder-1","name":"合集","scripts":[
            {"type":"script","id":"a","name":"first","content":"const a = 1"},
            {"type":"script","value":{"id":"a","name":"legacy","content":"const b = 2","buttons":[{"name":"run"}]}}
          ]},{"type":"folder","id":"legacy-folder","name":"旧版","value":[
            {"id":"a","name":"legacy child","content":"const c = 3","buttons":[]}
          ]}]
        """.trimIndent()
        val result = RpTavernImporter.parse(input).scripts
        assertEquals(3, result.size)
        assertEquals(3, result.map { it.id }.distinct().size)
        assertTrue(result.all { it.sourceId == "a" && !it.enabled })
        assertEquals("合集", result[0].folder)
        assertEquals("folder-1", result[0].folderSourceId)
        assertEquals("旧版", result[2].folder)
        assertEquals("run", result[1].buttons.single().name)
    }

    @Test
    fun explicitCardExtractionAndUnsupportedRemoteImports() {
        val result = RpTavernImporter.parse("""
            {"data":{"extensions":{"tavern_helper":{"scripts":[{"type":"script","name":"remote",
              "content":"import 'https://example.invalid/script.js'"}]}}}}
        """.trimIndent())
        val script = result.scripts.single()
        assertTrue(script.blockedReasons.isNotEmpty())
        val config = RpConfig(enabled = true, extensions = RpExtensions(tavernScripts = listOf(script.copy(enabled = true))))
        assertTrue(config.enabledTavernScripts().isEmpty())
        assertTrue(result.warnings.isNotEmpty())
    }

    @Test
    fun appendKeepsExistingConsentButNeverImportsConsent() {
        val script = RpTavernImporter.parse("""{"type":"script","name":"one","content":"const x = 1"}""").scripts.single()
        val old = script.copy(enabled = true)
        val merged = RpTavernImporter.append(listOf(old), listOf(old))
        assertTrue(merged[0].enabled)
        assertFalse(merged[1].enabled)
        assertNotEquals(merged[0].id, merged[1].id)
        assertTrue(RpConfig(extensions = RpExtensions(tavernScripts = merged)).enabledTavernScripts().isEmpty())
        assertEquals(listOf(old), RpConfig(enabled = true, extensions = RpExtensions(tavernScripts = merged)).enabledTavernScripts())
    }

    @Test
    fun malformedUnboundedAndUnknownPackagesRejected() {
        fun rejects(source: String) {
            assertTrue(runCatching { RpTavernImporter.parse(source) }.isFailure)
        }
        rejects("""{"type":"folder","name":"x","scripts":[{"type":"folder","name":"nested","scripts":[]}]}""")
        rejects("""{"api_key":"private","data":{"unknown":{"script":"evil"}}}""")
        rejects("[".repeat(55) + "]".repeat(55))
        rejects("""{"type":"script","name":"large","content":"${"x".repeat(RpTavernImporter.MAX_SOURCE_BYTES + 1)}"}""")
        val valid = RpTavernImporter.parse("""{"type":"script","name":"x","content":"1"}""").scripts
        assertTrue(runCatching { RpTavernImporter.append(emptyList(), List(RpTavernImporter.MAX_SCRIPTS + 1) { valid[0] }) }.isFailure)
    }

    @Test
    fun buttonLimitsMatchRuntimeBeforeImportOrRestore() {
        fun source(names: List<String>): String = buildJsonObject {
            put("type", "script")
            put("name", "button-test")
            put("content", "1")
            put("buttons", buildJsonArray {
                names.forEach { name -> add(buildJsonObject { put("name", name); put("visible", true) }) }
            })
        }.toString()
        val limit = RpTavernImporter.MAX_BUTTONS
        val length = RpTavernImporter.MAX_BUTTON_NAME_LENGTH
        val names = List(limit - 1) { "button-$it" } + "x".repeat(length)
        val imported = RpTavernImporter.parse(source(names)).scripts.single()
        assertEquals(limit, imported.buttons.size)
        assertEquals(length, imported.buttons.last().name.length)
        for (invalid in listOf(
            names + "exceeds-count",
            listOf("x".repeat(length + 1)),
            listOf("duplicate", "duplicate"),
            listOf("control\u0001"),
        )) {
            assertTrue(runCatching { RpTavernImporter.parse(source(invalid)) }.isFailure)
            val restored = imported.copy(buttons = invalid.map { RpTavernButton(it) })
            assertTrue(runCatching { RpTavernImporter.validateRegistry(listOf(restored)) }.isFailure)
        }
    }
}
