package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RpImportPreflightTest {
    private fun inspect(text: String) = RpImportPreflight.inspect(RpImportPreflight.parse(text))

    @Test
    fun rootCombinationsAreDetectedIndependently() {
        val inputs = listOf(
            "description" to JsonPrimitive("RP_SENTINEL"),
            "prompts" to JsonArray(listOf(buildJsonObject { put("identifier", "P") })),
            "entries" to JsonArray(listOf(buildJsonObject { put("content", "W") })),
            "scripts" to JsonArray(listOf(buildJsonObject { put("type", "script"); put("content", "S") })),
            "qrList" to JsonArray(listOf(buildJsonObject { put("message", "Q") })),
        )
        val kinds = listOf(RpImportPreflight.Kind.CARD, RpImportPreflight.Kind.PRESET,
            RpImportPreflight.Kind.WORLD, RpImportPreflight.Kind.SCRIPT, RpImportPreflight.Kind.REPLIES)
        for (mask in 1 until (1 shl inputs.size)) {
            val expected = kinds.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            val obj = JsonObject(mapOf("name" to JsonPrimitive("synthetic")) +
                inputs.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toMap())
            val found = RpImportPreflight.inspect(obj)
            assertEquals("mask=$mask", expected, found.root.filterNot { it.weak }.map { it.kind }.toSet())
            for (candidate in kinds) {
                val allowed = runCatching { found.requireSelection(candidate) }.isSuccess
                assertEquals("mask=$mask candidate=$candidate", candidate in expected, allowed)
            }
            assertEquals("mask=$mask batch", expected == setOf(RpImportPreflight.Kind.CARD),
                runCatching { found.requireBatchCard() }.isSuccess)
        }
    }

    @Test
    fun nestedAttachmentsDoNotBecomeRootResources() {
        val value = """{"spec":"chara_card_v2","spec_version":"2.0","data":{
            "name":"Iris","description":"pilot","character_book":{"entries":[{"content":"W"}]},
            "extensions":{"tavern_helper":{"scripts":[{"type":"script","value":{"name":"S","content":"throw 'never executed'"}}]},
            "regex_scripts":[{"findRegex":"R"}]}}}"""
        val report = inspect(value)
        assertEquals(listOf(RpImportPreflight.Kind.CARD), report.root.map { it.kind })
        assertEquals(setOf(RpImportPreflight.Kind.WORLD, RpImportPreflight.Kind.SCRIPT, RpImportPreflight.Kind.REGEX),
            report.attachments.map { it.kind }.toSet())
        report.requireBatchCard()
        val parsed = RpImportPreflight.card(value.toByteArray()).first
        assertEquals("pilot", parsed.profile.description)
        assertTrue("never executed" in parsed.source.toString())
        val input = RpImportPreflight.parse(value)
        val (world, _) = RpImportPreflight.world(input)
        assertEquals("W", world["entries"]!!.jsonArray.single().jsonObject["content"]!!.jsonPrimitive.content)
        val (scripts, _) = RpImportPreflight.scripts(input)
        assertTrue("never executed" in scripts.toString())
        assertTrue(scripts is JsonArray)
        val mixed = JsonObject(input.jsonObject + ("scripts" to JsonArray(listOf(buildJsonObject {
            put("name", "root script")
            put("content", "ROOT")
        }))))
        val (rootScripts, _) = RpImportPreflight.scripts(mixed)
        assertTrue("ROOT" in rootScripts.toString())
        assertFalse("never executed" in rootScripts.toString())
        val (attachmentScripts, _) = RpImportPreflight.scripts(mixed, preferAttachment = true)
        assertTrue("never executed" in attachmentScripts.toString())
        assertFalse("ROOT" in attachmentScripts.toString())
        val cardOnly = RpImportPreflight.card(mixed.toString().toByteArray()).first
        assertFalse("ROOT" in cardOnly.source.toString())
        assertTrue("never executed" in cardOnly.source.toString())
    }

    @Test
    fun wrongTypeNamedFilesAndEmptyPresetAreNotApplicable() {
        listOf("""{"name":"A","prompts":[]}""", """{"name":"A","entries":[]}""",
            """{"name":"A","qrList":[]}""", """{"name":"A","type":"script","content":"S"}"""
        ).forEach {
            val result = runCatching { RpImportPreflight.card(it.toByteArray()) }
            assertTrue("wrong type $it", result.isFailure)
        }
        val weak = """{"name":"A","content":"ambiguous"}"""
        assertTrue(inspect(weak).root.all { it.weak })
        assertEquals("A", RpImportPreflight.card(weak.toByteArray()).first.profile.character)
        assertTrue(runCatching { RpImportPreflight.card(weak.toByteArray(), batch = true) }.isFailure)
        assertTrue(runCatching { RpImportPreflight.preset("""{"prompts":[]}""") }.isFailure)
        val mixed = """{"name":"A","description":"D","prompts":[{"identifier":"x","content":"P"}]}"""
        val preset = RpImportPreflight.preset(mixed).first
        val card = RpImportPreflight.card(mixed.toByteArray()).first
        assertEquals("P", preset.entries.single().content)
        assertEquals("D", card.profile.description)
        assertTrue(runCatching { RpImportPreflight.card(mixed.toByteArray(), batch = true) }.isFailure)
    }

    @Test
    fun cardEnvelopeCannotHidePeerResourcesFromSingleBatchOrAssistantImport() {
        val peers = listOf(
            ""","prompts":[{"identifier":"P","content":"preset"}]""",
            ""","entries":[{"content":"world"}]""",
            ""","archiveType":"operit_chat_archive","chats":[]""",
            ""","scripts":[{"type":"script","name":"S","content":"script"}]""",
            ",\"display_name\":\"Plugin\",\"js\":\"index.js\"",
            ""","data":{"name":"Another","description":"D"}""",
        )
        peers.forEach { peer ->
            val text = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Example","description":"D"${peer}}}"""
            assertTrue(runCatching { RpImportPreflight.card(text.toByteArray()) }.isFailure)
            assertTrue(runCatching { RpImportPreflight.card(text.toByteArray(), batch = true) }.isFailure)
            assertTrue(runCatching { RpImportPreflight.standaloneCardRoot(RpImportPreflight.parse(text).jsonObject) }.isFailure)
        }
        val pure = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Example","description":"D","character_book":{"entries":[]},"extensions":{"regex_scripts":[]}}}"""
        assertEquals("Example", RpImportPreflight.card(pure.toByteArray(), batch = true).first.profile.character)
        assertEquals(setOf(RpImportPreflight.Kind.WORLD, RpImportPreflight.Kind.REGEX),
            RpImportPreflight.standaloneCardRoot(RpImportPreflight.parse(pure).jsonObject).attachments.map { it.kind }.toSet())
        val mixedRoot = """{"name":"Example","description":"D","prompts":[{"identifier":"P","content":"preset"}]}"""
        assertEquals("Example", RpImportPreflight.card(mixedRoot.toByteArray()).first.profile.character)
        assertTrue(runCatching { RpImportPreflight.standaloneCardRoot(RpImportPreflight.parse(mixedRoot).jsonObject) }.isFailure)
    }

    @Test
    fun cancelledStaleAndRepeatedApprovalsDoNotMutateDraftAndRetryWorks() {
        val initial = RpConfig(preset = basicRpPreset(), profile = RpProfile(character = "Original"))
        val next = RpImportPreflight.card("""{"name":"B","description":"new"}""".toByteArray()).first
        val changed = initial.copy(profile = initial.profile.copy(character = "Changed"))
        val cancelled = RpImportConfirmation(next, initial)
        cancelled.cancel()
        assertNull(cancelled.consume(initial))
        val stale = RpImportConfirmation(next, initial)
        assertNull(stale.consume(changed))
        assertNull(stale.consume(initial))
        val valid = RpImportConfirmation(next, changed)
        var draft = changed
        var commits = 0
        repeat(4) {
            valid.consume(draft)?.let { card ->
                commits++
                draft = draft.withCard(card)
            }
        }
        assertEquals(1, commits)
        assertEquals("B", draft.profile.character)
        assertEquals(initial.preset, draft.preset)
        assertEquals("Original", initial.profile.character)
    }

    @Test
    fun chatAndPluginExportsHaveDistinctRootEvidenceForEveryWrongSlot() {
        val fixtures = mapOf(
            RpImportPreflight.Kind.CARD to """{"name":"C","description":"CARD"}""",
            RpImportPreflight.Kind.PRESET to """{"name":"P","prompts":[{"identifier":"P","content":"PRESET"}]}""",
            RpImportPreflight.Kind.SCRIPT to """{"name":"S","type":"script","content":"throw 'SCRIPT'"}""",
            RpImportPreflight.Kind.PLUGIN to """{"display_name":"Plugin","js":"index.js"}""",
            RpImportPreflight.Kind.CHAT to """{"name":"Conversation","archiveType":"operit_chat_archive","formatVersion":2,"chats":[{"id":"chat","messages":[{"baseMessage":{"sender":"user","content":"CHAT"}}]}]}""",
        )
        // Keep name conflicts deterministic while stitching exact root fields; the format markers
        // and expected kinds are independent of the selected parser return values.
        val pairs = fixtures.mapValues { (_, text) -> RpImportPreflight.parse(text).jsonObject }
        val kinds = fixtures.keys.toList()
        for (mask in 1 until (1 shl kinds.size)) {
            val expected = kinds.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            val obj = JsonObject(expected.fold(emptyMap<String, JsonElement>()) { all, kind -> all + pairs.getValue(kind) })
            val report = RpImportPreflight.inspect(obj)
            assertEquals("mask=$mask", expected, report.root.filterNot { it.weak }.map { it.kind }.toSet())
            for (kind in kinds) {
                val accepted = runCatching { report.requireSelection(kind) }.isSuccess
                assertEquals("mask=$mask expected slot=$kind", kind in expected, accepted)
            }
            assertEquals(expected == setOf(RpImportPreflight.Kind.CHAT),
                runCatching { RpImportPreflight.requirePureOperit(obj) }.isSuccess)
            if (RpImportPreflight.Kind.CARD in expected) {
                val card = RpImportPreflight.card(obj.toString().toByteArray()).first
                assertEquals("CARD", card.profile.description)
                assertFalse("prompts" in card.source)
                assertFalse("chats" in card.source)
                assertFalse("js" in card.source)
                assertFalse("content" in card.source)
            } else {
                assertTrue(runCatching { RpImportPreflight.card(obj.toString().toByteArray()) }.isFailure)
            }
            if (RpImportPreflight.Kind.PRESET in expected) {
                val preset = RpImportPreflight.preset(obj.toString()).first
                assertEquals("PRESET", preset.entries.single().content)
                assertFalse("description" in preset.source)
                assertFalse("chats" in preset.source)
                assertFalse("js" in preset.source)
                assertFalse("content" in preset.source)
            }
        }
        val chatboxSession = """{"id":"chat","name":"Conversation","messages":[{"role":"user","content":"history"}]}"""
        assertEquals(listOf(RpImportPreflight.Kind.CHAT), inspect(chatboxSession).root.filterNot { it.weak }.map { it.kind })
        assertTrue(runCatching { RpImportPreflight.card(chatboxSession.toByteArray()) }.isFailure)
        assertTrue(runCatching { RpImportPreflight.requirePureOperit(RpImportPreflight.parse(chatboxSession)) }.isFailure)
        assertTrue(runCatching { RpImportPreflight.parse("""{"name":"C"}{"prompts":[]}""") }.isFailure)
        assertTrue(runCatching { RpImportPreflight.parse("""{"name":"C","\u006eame":"P"}""") }.isFailure)
        assertTrue(runCatching { RpImportPreflight.parse("""{"prompts":[],"prompts":[{"identifier":"X"}]}""") }.isFailure)
        val native = """{"id":"native","assistantId":"A","messageNodes":[]}"""
        assertTrue(inspect(native).root.any { it.kind == RpImportPreflight.Kind.CHAT })
    }

    @Test
    fun namedChatsAreNeverImportedAsLegacyScriptsEvenInsideMixedArrays() {
        val messages = """[{"name":"Iris","role":"assistant","content":"A fictional greeting"},{"name":"Player","role":"user","content":"Reply"}]"""
        val chat = RpImportPreflight.parse(messages)
        val report = RpImportPreflight.inspect(chat)
        assertEquals(listOf(RpImportPreflight.Kind.CHAT), report.root.map { it.kind })
        assertTrue(runCatching { RpImportPreflight.scripts(chat) }.isFailure)
        assertTrue(runCatching { RpImportPreflight.scripts(chat.jsonArray.first()) }.isFailure)

        val explicit = buildJsonObject {
            put("type", "script")
            put("name", "explicit")
            put("content", "throw 'never executed'")
        }
        val weak = buildJsonObject { put("name", "ambiguous"); put("content", "other body") }
        val mixed = JsonArray(chat.jsonArray + explicit + weak)
        val (selected, mixedReport) = RpImportPreflight.scripts(mixed)
        assertEquals(1, mixedReport.root.single { it.kind == RpImportPreflight.Kind.SCRIPT }.count)
        assertEquals(2, mixedReport.root.single { it.kind == RpImportPreflight.Kind.CHAT }.count)
        assertEquals(JsonArray(listOf(explicit)), selected)
        assertFalse("fictional greeting" in selected.toString())
        assertTrue(runCatching { RpImportPreflight.scripts(JsonArray(chat.jsonArray + weak)) }.isFailure)
        val dialogueWithContainer = JsonObject(chat.jsonArray.first().jsonObject + ("scripts" to JsonArray(listOf(explicit))))
        assertTrue(runCatching { RpImportPreflight.scripts(JsonArray(listOf(dialogueWithContainer))) }.isFailure)
        assertEquals(JsonArray(listOf(explicit)), RpImportPreflight.scripts(JsonArray(listOf(dialogueWithContainer, explicit))).first)
        assertEquals(JsonArray(listOf(weak)), RpImportPreflight.scripts(JsonArray(listOf(weak))).first)
        assertEquals(JsonArray(listOf(explicit)), RpImportPreflight.scripts(buildJsonObject {
            put("scripts", mixed)
        }).first)
        assertTrue(runCatching { RpImportPreflight.scripts(buildJsonObject { put("scripts", chat) }) }.isFailure)
    }

    @Test
    fun duplicateDecodedObjectKeysRejectAtAnyDepthButSiblingsMayRepeat() {
        val duplicateNested = listOf(
            """{"data":{"name":"C","name":"D"}}""",
            """{"data":{"name":"C","\u006eame":"D"}}""",
            """[{"role":"assistant","role":"user"}]""",
            """{"extensions":{"scripts":[{"content":"A","\u0063ontent":"B"}]}}""",
            """{"data":{"character_book":{"entries":{"1":{"keys":["x"],"keys":["y"]}}}}}""",
        )
        duplicateNested.forEach {
            assertThrows(IllegalArgumentException::class.java) { RpImportPreflight.parse(it) }
        }
        val siblings = """{"data":{"name":"C"},"other":{"name":"D"},"rows":[{"role":"assistant"},{"role":"user"}]}"""
        val expected = RpImportPreflight.parse(siblings).jsonObject
        assertEquals("C", expected["data"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("D", expected["other"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(2, expected["rows"]!!.jsonArray.size)
        assertTrue(runCatching { RpImportPreflight.parse("""{"data":[}""") }.isFailure)
        assertTrue(runCatching {
            RpImportPreflight.card("""{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"C","description":"A","description":"B"}}""".toByteArray())
        }.isFailure)
        assertEquals("C", RpImportPreflight.card("""{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"C","description":"A"}}""".toByteArray()).first.profile.character)
    }

    @Test
    fun boundedDepthUtf8AndRetry() {
        val valid = """{"name":"Iris","description":"${"{".repeat(70)}"}"""
        assertEquals("Iris", RpImportPreflight.card(valid.toByteArray()).first.profile.character)
        val quoted = """{"name":"Iris","description":"a\"[{]}\\b"}"""
        assertEquals("Iris", RpImportPreflight.card(quoted.toByteArray()).first.profile.character)
        val tooDeep = "[".repeat(65) + "0" + "]".repeat(65)
        assertThrows(IllegalArgumentException::class.java) { RpImportPreflight.parse(tooDeep) }
        assertThrows(IllegalArgumentException::class.java) { RpImportPreflight.parse("""{"x":"🍊"}""", 11) }
        assertTrue(runCatching { RpImportPreflight.preset("""{"prompts":[{"identifier":"x"}""") }.isFailure)
        assertEquals("foo", RpImportPreflight.preset("""{"prompts":[{"identifier":"foo"}]}""").first.entries.single().identifier)
    }
}
