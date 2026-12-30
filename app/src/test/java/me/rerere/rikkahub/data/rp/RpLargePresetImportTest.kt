package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

/** Synthetic only: no external preset contents or private prompt strings. */
class RpLargePresetImportTest {
    private fun largePreset(): JsonObject = buildJsonObject {
        putJsonArray("prompts") {
            repeat(346) { index ->
                addJsonObject {
                    put("identifier", "synthetic-$index")
                    put("name", "Prompt $index")
                    put("role", "system")
                    put("content", "A".repeat(if (index == 0) 3522 else 1500))
                    put("enabled", index < 86)
                    put("marker", false)
                    put("injection_position", 0)
                    putJsonArray("injection_trigger") {}
                    put("synthetic_metadata", index)
                }
            }
        }
        putJsonArray("prompt_order") {
            addJsonObject {
                put("character_id", 100001)
                putJsonArray("order") {
                    repeat(295) { index -> addJsonObject {
                        put("identifier", "synthetic-$index")
                        put("enabled", index < 86)
                    } }
                }
            }
        }
        putJsonObject("extensions") {
            putJsonArray("regex_scripts") {
                repeat(20) { index -> addJsonObject {
                    put("scriptName", "Synthetic display $index")
                    put("findRegex", "^([a-z]+)$")
                    put("replaceString", "B".repeat(if (index == 0) 30059 else 6000))
                    putJsonArray("placement") { add(JsonPrimitive(2)) }
                    put("markdownOnly", true)
                    put("promptOnly", false)
                } }
            }
        }
    }

    @Test fun extensionlessOrOpaqueDocumentStreamUsesOnlyStrictJsonContents() {
        val bytes = largePreset().toString().toByteArray(Charsets.UTF_8)
        assertTrue(bytes.size in 650_000..1_000_000)
        // The exact UI entry point is the stream overload: no file name or MIME argument.
        val (preset, report) = ByteArrayInputStream(bytes).use { RpImportPreflight.preset(it) }
        assertEquals(346, preset.entries.size)
        assertEquals("100001", preset.selectedOrder)
        assertEquals(295, preset.orders.single().items.size)
        assertEquals(86, preset.orders.single().items.count { it.enabled })
        assertEquals(3522, preset.entries.first().content.length)
        assertEquals(20, report.attachments.single { it.kind == RpImportPreflight.Kind.REGEX }.count)
        val rules = preset.source["extensions"]!!.jsonObject["regex_scripts"]!!.jsonArray
        assertEquals(30059, rules.first().jsonObject["replaceString"]!!.jsonPrimitive.content.length)
        assertTrue(preset.importWarnings.size >= 346)
        // Reading and preflight are data-only. Explicit consent is still necessary for attachment import.
    }

    @Test fun invalidOpaqueDocumentsKeepResourceBoundaryAndSizeLimit() {
        val invalid = listOf(
            "not JSON".toByteArray(),
            "{\"name\":\"Example\",\"description\":\"not a preset\"}".toByteArray(),
            "{\"prompts\":[{\"identifier\":\"same\"},{\"identifier\":\"same\"}]}".toByteArray(),
            byteArrayOf(0xC3.toByte(), 0x28),
            ByteArray(RpImporter.MAX_BYTES + 1) { 32 },
        )
        invalid.forEachIndexed { index, bytes ->
            assertTrue("case $index", runCatching {
                ByteArrayInputStream(bytes).use { RpImportPreflight.preset(it) }
            }.isFailure)
        }
        val validBom = "\uFEFF{\"prompts\":[{\"identifier\":\"ok\",\"content\":\"synthetic\"}]}".toByteArray()
        assertEquals("ok", ByteArrayInputStream(validBom).use { RpImportPreflight.preset(it) }.first.entries.single().identifier)
    }

    @Test fun legacyTwoMiBBoundNoLongerRejectsLargePresetButScriptIsStillWrongSlot() {
        val prompts = buildJsonArray {
            repeat(464) { i -> addJsonObject {
                put("identifier", "fixture-$i")
                put("name", "synthetic")
                put("content", "A".repeat(5000))
                put("enabled", i % 2 == 0)
            } }
        }
        val root = buildJsonObject { put("prompts", prompts) }
        val bytes = root.toString().encodeToByteArray()
        assertTrue(bytes.size > RpImporter.MAX_SMALL_RESOURCE_BYTES)
        val (preset, _) = bytes.inputStream().use { RpImportPreflight.preset(it) }
        assertEquals(464, preset.entries.size)
        assertEquals(232, preset.orders.single().items.count { it.enabled })
        val script = buildJsonObject {
            put("type", "script")
            put("name", "inert script")
            put("content", "X".repeat(2_251_459))
        }.toString().encodeToByteArray()
        assertTrue(runCatching { script.inputStream().use { RpImportPreflight.preset(it) } }.isFailure)
    }

    @Test fun largeDualOrderPresetRoundTripRequestsOnlySelectedEnabledEntries() {
        // Synthesized dimensions from reported schema counts, not any private preset text.
        val root = buildJsonObject {
            putJsonArray("prompts") {
                repeat(464) { i -> addJsonObject {
                    put("identifier", "fixture-$i")
                    put("name", "item-$i")
                    put("content", if (i == 0) "zero {{char}}" else "item-$i:" + "A".repeat(900))
                    put("role", if (i % 3 == 0) "user" else if (i % 3 == 1) "assistant" else "system")
                    put("injection_position", 0)
                    if (i == 0) put("synthetic_group", "editor-only")
                } }
            }
            putJsonArray("prompt_order") {
                addJsonObject {
                    put("character_id",100000)
                    put("xiaobai_ext", "editor-only")
                    putJsonArray("order") {
                        repeat(454) { i -> addJsonObject {
                            put("identifier", "fixture-$i")
                            put("enabled", i >= 450)
                        } }
                    }
                }
                addJsonObject {
                    put("character_id",100001)
                    putJsonArray("order") {
                        repeat(454) { i -> addJsonObject {
                            put("identifier", "fixture-$i")
                            put("enabled", i < 117)
                        } }
                    }
                }
            }
            putJsonObject("extensions") { put("synthetic_customizer", buildJsonObject { put("folded", true) }) }
        }
        val (preset, _) = root.toString().encodeToByteArray().inputStream().use { RpImportPreflight.preset(it) }
        assertEquals(464, preset.entries.size)
        assertEquals(454, preset.orders.first().items.size)
        assertEquals(117, preset.orders.last().items.count { it.enabled })
        assertEquals("100001", preset.selectedOrder)
        assertTrue(preset.importWarnings.any { it.contains("xiaobai_ext") })
        assertEquals(JsonPrimitive("editor-only"), preset.source["prompt_order"]!!.jsonArray.first().jsonObject["xiaobai_ext"])
        val cfg = RpConfig(enabled = true, preset = preset, profile = RpProfile(character = "Synthetic"))
        val history = listOf(UIMessage.user("existing-history"))
        val first = RpAssembler.assemble(cfg, history)
        assertEquals(118, first.messages.size)
        assertEquals("zero Synthetic", first.messages.first().toText())
        assertEquals(MessageRole.USER, first.messages[0].role)
        assertEquals(MessageRole.ASSISTANT, first.messages[1].role)
        assertEquals(MessageRole.SYSTEM, first.messages[2].role)
        assertTrue(first.messages.dropLast(1).sumOf { it.toText().length } > 100_000)
        assertEquals("existing-history", first.messages.last().toText())
        assertTrue(first.messages.dropLast(1).none { it.toText().startsWith("item-117:") })

        val alternative = preset.copy(selectedOrder = "100000")
        val alternateRequest = RpAssembler.assemble(cfg.copy(preset = alternative), history)
        assertEquals(5, alternateRequest.messages.size)
        assertTrue(alternateRequest.messages.first().toText().startsWith("item-450:"))
        assertTrue(alternateRequest.messages.none { it.toText().startsWith("zero ") })

        // Simulate a user reordering/swapping a prompt selection without touching the first snapshot.
        val order = alternative.orders.first()
        val edited = order.copy(items = order.items.reversed().map {
            if (it.identifier == "fixture-453") it.copy(enabled = false) else it
        })
        val modified = cfg.copy(preset = alternative.copy(orders = listOf(edited, alternative.orders.last())))
        val restored = Json.decodeFromString(RpConfig.serializer(), Json.encodeToString(RpConfig.serializer(), modified))
        val replay = RpAssembler.assemble(restored, history)
        assertEquals(listOf("item-452", "item-451", "item-450"), replay.messages.dropLast(1).map { it.toText().substringBefore(":") })
        assertEquals(first.messages.map { it.toText() }, RpAssembler.assemble(cfg, history).messages.map { it.toText() })
        assertEquals(117, cfg.preset!!.orders.last().items.count { it.enabled })
    }


    @Test fun combinedCardAndPresetRegexCapIsObservableAndNeverGrantsRequestRules() {
        fun source(start: Int, count: Int) = buildJsonObject {
            putJsonObject("extensions") {
                putJsonArray("regex_scripts") {
                    repeat(count) { offset -> addJsonObject {
                        val n = start + offset
                        put("scriptName", "rule-$n")
                        put("findRegex", "^tag-$n$")
                        put("replaceString", "safe-$n")
                        putJsonArray("placement") { add(JsonPrimitive(2)) }
                        put("markdownOnly", true)
                        put("promptOnly", false)
                    } }
                }
            }
        }
        val preset = RpExtensions().withPresetCards(source(0, 55))
        val combined = preset.withPresetCards(source(55, 10), sourceSlot = "card")
        assertEquals(65, combined.rules.size)
        assertFalse(combined.ruleImportIssues.any { it.contains("未加入") })
        assertTrue(combined.rules.all { !it.request && !it.worldInfo })
        assertTrue(combined.rules.any { it.name == "rule-64" })
        val cfg = RpConfig(enabled = true, extensions = combined)
        assertEquals("safe-63", RpExtensionEngine.view(cfg, "tag-63").text)
        assertEquals("safe-64", RpExtensionEngine.view(cfg, "tag-64").text)
    }

}
