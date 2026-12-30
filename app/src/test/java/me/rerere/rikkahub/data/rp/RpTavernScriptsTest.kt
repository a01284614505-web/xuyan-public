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

    private fun paddedScript(size: Int, multibyte: Boolean = false): String {
        val prefix = "/*"
        val suffix = "*/1;"
        val padding = size - prefix.length - suffix.length
        val fill = if (multibyte) "汉".repeat(padding / 3) + "a".repeat(padding % 3)
            else "a".repeat(padding)
        return (prefix + fill + suffix).also { assertEquals(size, it.encodeToByteArray().size) }
    }

    private fun scriptObject(name: String, source: String): JsonObject = buildJsonObject {
        put("type", "script")
        put("name", name)
        put("content", source)
        put("enabled", true) // Source flag must never grant execution.
    }

    @Test fun exactUtf8SourceBudgetsMatchImportRestoreAndRuntimeRegistry() {
        assertEquals(256 * 1024, RpTavernImporter.MAX_SOURCE_BYTES)
        for (size in listOf(65_535, 65_536, 65_537, 142_948, 105_169, 94_785, 262_143, 262_144)) {
            val source = paddedScript(size, multibyte = size > 100_000)
            val imported = RpTavernImporter.parse(scriptObject("source-$size", source).toString()).scripts.single()
            assertEquals(size, imported.content.encodeToByteArray().size)
            assertFalse(imported.enabled)
            assertTrue(imported.sourceEnabled)
            val restored = Json.decodeFromString(RpTavernScript.serializer(),
                Json.encodeToString(RpTavernScript.serializer(), imported.copy(enabled = true)))
            RpTavernImporter.validateRegistry(listOf(restored))
            val cfg = RpConfig(enabled = true, extensions = RpExtensions(tavernScripts = listOf(restored)))
            assertEquals(listOf(restored), cfg.enabledTavernScripts())
        }
        val source = paddedScript(262_145, multibyte = true)
        assertTrue(source.length < RpTavernImporter.MAX_SOURCE_BYTES)
        val oversized = scriptObject("utf8-over", source)
        val importedError = runCatching { RpTavernImporter.parse(oversized.toString()) }.exceptionOrNull()
        val restoredError = runCatching {
            RpTavernImporter.validateRegistry(listOf(RpTavernScript(name = "utf8-over", content = source)))
        }.exceptionOrNull()
        for (problem in listOf(importedError, restoredError)) {
            assertTrue(problem is IllegalArgumentException)
            val detail = requireNotNull(problem).message.orEmpty()
            assertTrue(detail.contains("utf8-over"))
            assertTrue(detail.contains("262145"))
            assertTrue(detail.contains("262144"))
        }
    }

    @Test fun oversizedItemAndAggregateRejectTheEntireBatchWithoutChangingOldConfig() {
        val old = RpTavernScript(id = "existing", name = "existing", content = "1;", enabled = true)
        val previous = listOf(old)
        val mixed = JsonArray(listOf(scriptObject("valid", paddedScript(65_537)),
            scriptObject("oversized", paddedScript(262_145, multibyte = true))))
        val bad = runCatching { RpTavernImporter.parse(mixed.toString()) }
        assertTrue(bad.isFailure)
        assertTrue(bad.exceptionOrNull()!!.message.orEmpty().contains("oversized"))
        assertEquals(listOf(old), previous)
        val directBad = RpTavernScript(name = "oversized", content = paddedScript(262_145, true))
        assertTrue(runCatching { RpTavernImporter.append(previous, listOf(directBad)) }.isFailure)
        val valid = RpTavernScript(name = "first-big", content = paddedScript(262_144))
        val alsoValid = RpTavernScript(name = "second-big", content = paddedScript(262_144))
        val aggregate = runCatching { RpTavernImporter.append(previous, listOf(valid, alsoValid)) }
        assertTrue(aggregate.isFailure)
        assertTrue(aggregate.exceptionOrNull()!!.message.orEmpty().contains("second-big"))
        assertTrue(aggregate.exceptionOrNull()!!.message.orEmpty().contains("524288"))
        assertEquals(listOf(old), previous)
        assertTrue(previous.single().enabled)
        val approved = RpTavernImporter.append(previous, listOf(valid.copy(enabled = true, presetEditConversation = "old-conversation")))
        assertEquals(old, approved.first())
        assertFalse(approved.last().enabled)
        assertNull(approved.last().presetEditConversation)
        assertNotEquals(valid.id, approved.last().id)
    }

    @Test fun rawJsImporterUsesSameSourceBudgetAndReportsScopedPresetConsent() {
        val inspector = me.rerere.rikkahub.data.rp.tavern.TavernExtensionImporter
        assertEquals(RpTavernImporter.MAX_SOURCE_BYTES, inspector.MAX_JS_BYTES)
        val valid = paddedScript(262_144, true)
        val result = inspector.inspect(valid.encodeToByteArray().inputStream(), "large.js")
        assertTrue(result.blockingReasons.toString(), result.supported)
        assertEquals(valid, result.source)
        val invalid = runCatching { inspector.inspect(paddedScript(262_145, true).encodeToByteArray().inputStream(), "large.js") }
        assertTrue(invalid.isFailure)
        val helper = RpTavernImporter.parse(scriptObject("unsupported-host", """
            eventOn(tavern_events.MESSAGE_RECEIVED, () => { getPreset(); updatePreset({}); document.body; localStorage.getItem('x'); setTimeout(() => {}, 5); });
        """.trimIndent()))
        assertTrue(helper.scripts.single().sourceEnabled)
        assertFalse(helper.scripts.single().enabled)
        assertTrue(helper.warnings.any { it.contains("当前预设接口需脚本单独授权") })
        assertTrue(helper.warnings.any { it.contains("浏览器 DOM") })
        assertTrue(helper.warnings.any { it.contains("定时器") })
    }


}
