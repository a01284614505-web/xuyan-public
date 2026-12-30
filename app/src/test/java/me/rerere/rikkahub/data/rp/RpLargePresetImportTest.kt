package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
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
}
