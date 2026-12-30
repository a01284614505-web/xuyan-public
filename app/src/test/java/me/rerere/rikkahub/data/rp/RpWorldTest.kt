package me.rerere.rikkahub.data.rp

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class RpWorldTest {
    @Test
    fun fileRejectsDecodedDuplicateThenSelectsOnlyWorldOnRetry() {
        val mixed = """{"name":"Card","description":"peer role","prompts":[{"identifier":"p","content":"peer preset"}],
            "token_budget":128,"entries":[{"key":["港口"],"content":"船"}]}"""
        val duplicate = mixed.replace("\"key\"", """"k\u0065y":["old"],"key"""")
        assertThrows(IllegalArgumentException::class.java) {
            WorldImporter.parseFile(duplicate.encodeToByteArray(), "invalid")
        }
        val book = WorldImporter.parseFile(("\uFEFF" + mixed).encodeToByteArray(), "retry").book
        assertEquals(listOf("港口"), book.rows.single().keys)
        assertEquals(WorldBudgetMode.FIXED_TOKENS, book.budgetMode)
        assertEquals(128, book.tokenBudget)
        assertFalse("peer" in checkNotNull(book.original).toString())
    }

    @Test
    fun fileSelectsEmbeddedBookWithoutItsCard() {
        val card = """{"spec":"chara_card_v2","data":{"name":"Card","description":"peer role",
            "character_book":{"entries":[{"keys":["rain"],"content":"storm"}]}}}"""
        val book = WorldImporter.parseFile(card.encodeToByteArray(), "card").book
        assertEquals(listOf("rain"), book.rows.single().keys)
        assertEquals("storm", book.rows.single().text)
        assertFalse("peer" in checkNotNull(book.original).toString())
    }

    private fun parse(raw: String) = WorldImporter.parse(Json.parseToJsonElement(raw).jsonObject, "fixture")
    private fun RpWorld.hits(vararg texts: String) =
        resolve(texts.map { UIMessage.user(it) }, RpProfile(), linkedSetOf()) { true }.map { it.second }

    @Test fun recursionIsOptInBoundedAndOnlyAdmittedRowsFeedNextPass() {
        val book = parse("""{"entries":[
            {"keys":["alpha"],"content":"beta"},
            {"keys":["beta"],"content":"gamma","delayUntilRecursion":1},
            {"keys":["gamma"],"content":"alpha"},
            {"keys":["beta"],"content":"excluded","excludeRecursion":true}
        ]}""").book
        assertTrue(book.hits("other").isEmpty())
        assertEquals(listOf("beta"), book.hits("alpha"))
        assertEquals(listOf("beta", "gamma"), book.copy(maxSteps = 2).hits("alpha"))
        assertEquals(listOf("beta", "gamma", "alpha"), book.copy(maxSteps = 8).hits("alpha"))
        val blocked = book.rows.first().copy(preventRecursion = true)
        assertEquals(listOf("beta"), book.copy(maxSteps = 8, rows = listOf(blocked) + book.rows.drop(1)).hits("alpha"))
        assertTrue(book.copy(maxSteps = 8, characterBudget = 3).hits("alpha").isEmpty())
    }

    @Test fun selectiveLogicMatchesStEnumAndRequiresPrimary() {
        val rows = (0..3).map {
            WorldRow("row", "$it", listOf("gate"), false, true, false, listOf("red", "blue"), selectiveLogic = it)
        }
        val book = RpWorld("test", rows)
        assertTrue(book.hits("red blue").isEmpty())
        assertEquals(listOf("1", "2"), book.hits("gate"))
        assertEquals(listOf("0", "1"), book.hits("gate red"))
        assertEquals(listOf("0", "3"), book.hits("gate RED blue"))
    }

    @Test fun storyReplayDoesNotAdvanceOnPreviewOrLeakBetweenBranches() = runBlocking {
        val book = parse("""{"scan_depth":1,"entries":[
            {"keys":["gate"],"content":"lore","delay":2,"sticky":3,"cooldown":2}
        ]}""").book
        val config = RpConfig(enabled = true, world = book)
        val opening = UIMessage.assistant("gate").copy(isSynthetic = true, isRpOpening = true)
        val path = listOf(opening, UIMessage.user("gate"), UIMessage.assistant("quiet"), UIMessage.user("still"),
            UIMessage.assistant("gate"), UIMessage.user("gate"), UIMessage.assistant("gate"))
        suspend fun active(story: List<UIMessage>): Boolean {
            val result = assembleRpRequest(config, story.takeLast(1), story)
            assertEquals(1, result.messages.count { it.id == story.last().id })
            return result.messages.any { it.toText() == "lore" }
        }
        assertEquals(listOf(false, true, true, true, false, false, true), (1..7).map { active(path.take(it)) })
        assertFalse(active(listOf(opening, UIMessage.user("other"), path[2])))
        assertTrue(active(path.take(3)))
        assertTrue(active(path.take(2) + UIMessage.user("skip").copy(isSynthetic = true) +
            UIMessage.user("skip").copy(isContextCheckpoint = true) + path[2] + path[3]))
        assertTrue(active(path.take(3)))
    }

    @Test fun legacySnapshotAndEmptyPreviewPreserveSimpleDefaults() {
        val old = Json.decodeFromString<RpWorld>("""{"source":"old","rows":[
            {"name":"intro","text":"hello","keys":[],"constant":true,"enabled":true,"before":false}
        ]}""")
        assertEquals(1, old.maxSteps)
        assertEquals(listOf("hello"), old.hits())
        assertEquals(listOf("hello"), old.copy(rows = listOf(old.rows.single().copy(sticky = 2))).hits())
        assertTrue(old.copy(enabled = false).hits().isEmpty())
    }

    @Test fun priorityAdmissionThenInsertionAndIndependentBudgets() {
        val book = parse("""{"entry_budget":2,"token_budget":2,"entries":[
            {"constant":true,"content":"low","insertion_order":0},
            {"constant":true,"content":"last","priority":10,"insertion_order":20},
            {"constant":true,"content":"早","priority":9,"insertion_order":1}
        ]}""").book
        assertEquals(listOf("早", "last"), book.hits())
        assertEquals(listOf("last"), book.copy(entryBudget = 1).hits())
        assertEquals(listOf("last"), book.copy(tokenBudget = 1).hits())
        assertEquals(listOf("早"), book.copy(characterBudget = 1).hits())
        assertTrue(book.copy(tokenBudget = 0).hits().isEmpty())
    }

    @Test fun deterministicRollsAndGroupOverride() = runBlocking {
        val book = parse("""{"entries":[
            {"constant":true,"content":"lose","group":"a","groupOverride":true,"insertion_order":1},
            {"constant":true,"content":"win","group":"a","groupOverride":true,"insertion_order":9},
            {"constant":true,"content":"A","group":"b","groupWeight":1},
            {"constant":true,"content":"B","group":"b","groupWeight":2},
            {"constant":true,"content":"never","probability":0},
            {"constant":true,"content":"chance","probability":50},
            {"constant":true,"content":"always","useProbability":false,"probability":0}
        ]}""").book
        val config = RpConfig(enabled = true, world = book)
        val outcomes = (1..64).map { turn ->
            val expected = book.hits("text $turn")
            assertTrue("win" in expected && "always" in expected && "lose" !in expected && "never" !in expected)
            assertEquals(1, expected.count { it == "A" || it == "B" })
            val request = assembleRpRequest(config, listOf(UIMessage.user("text $turn")))
            assertEquals(expected, request.messages.filterIndexed { i, _ ->
                request.sources[i].startsWith("世界书 · ")
            }.map { it.toText() })
            "chance" in expected
        }
        assertEquals(setOf(true, false), outcomes.toSet())
    }

    @Test fun neutralStandaloneDefaultsAndUnsupportedDataSurviveRestore() {
        val result = parse("""{"future":42,"entries":{
            "0":{"uid":0,"key":["port"],"content":"light","keysecondary":[],"selective":true,"position":0,
                "role":0,"depth":4,"ignoreBudget":false,"triggers":[],"caseSensitive":null,"scanDepth":null,
                "delayUntilRecursion":0,"useGroupScoring":null,"outletName":"","characterFilter":[]},
            "1":{"disable":true,"constant":true,"content":"off"},
            "2":{"constant":true,"content":"unsafe","vectorized":true,"api_key":"secret"},
            "3":{"constant":true,"content":"unsafe","extensions":{"future_rule":1}}
        }}""")
        assertEquals(2, result.skipped.size)
        val restored = Json.decodeFromString<RpWorld>(Json.encodeToString(result.book))
        assertEquals(listOf("light"), restored.hits("PORT"))
        assertFalse(restored.rows.last().enabled)
        assertTrue(restored.diagnostics.any { "vectorized" in it })
        assertTrue("future_rule" in restored.original.toString())
        assertFalse("secret" in restored.original.toString())
    }

    @Test fun jsonAndPngRulesReachRequestWithDepthRoleAndNoHistoryMutation() = runBlocking {
        val card = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Guide","description":"test",
            "first_mes":"hi","character_book":{"recursive_scanning":true,"entries":[
                {"keys":["gate"],"content":"bridge","extensions":{"position":0,"prevent_recursion":false}},
                {"keys":["bridge"],"content":"cross","position":"after_char","extensions":{
                    "position":4,"depth":1,"role":2,"probability":100,"delay_until_recursion":true}},
                {"keys":["gate"],"content":"end","extensions":{"position":4,"depth":0,"role":1}},
                {"keys":["gate"],"content":"deep","extensions":{"position":4,"depth":2,"role":0}}
            ]}}}"""
        for (bytes in listOf(card.toByteArray(), png(card))) {
            val imported = RpCardImporter.importCard(bytes)
            val world = WorldImporter.parse(checkNotNull(imported.embeddedBook), "embedded").book
            val input = UIMessage.user("gate")
            val config = RpConfig(enabled = true, world = world).withCard(imported)
            val result = assembleRpRequest(config, listOf(input))
            assertEquals(listOf("cross", "gate", "end"), result.messages.takeLast(3).map { it.toText() })
            assertEquals(input, result.messages[result.messages.lastIndex - 1])
            assertEquals(MessageRole.ASSISTANT, result.messages.takeLast(3).first().role)
            assertEquals(MessageRole.USER, result.messages.last().role)
            assertTrue(result.messages.last().isSynthetic)
            assertTrue(result.messages.none { it.toText() == "deep" })
            assertTrue(result.warnings.any { "深度不足" in it })
        }
    }

    @Test fun relativeSlotUsesPresetIdentityAndNeverSilentlyEscalates() = runBlocking {
        val rows = (0 until 26).map { i ->
            WorldRow("row$i", "lore-$i", if (i < 18) emptyList() else listOf("keyword-$i"),
                i < 18, true, false, insertionOrder = i)
        }
        val world = RpWorld("fixture", rows)
        val input = UIMessage.user("keyword-20")
        for ((slotRole, expectedRole) in mapOf(
            "system" to MessageRole.SYSTEM, "user" to MessageRole.USER, "assistant" to MessageRole.ASSISTANT,
        )) {
            val entries = listOf(
                RpEntry("charDescription", "Character", marker = true),
                RpEntry("worldInfoAfter", "After", role = slotRole, marker = true),
                RpEntry("chatHistory", "History", marker = true),
            )
            val order = RpOrder("test", entries.map { RpOrderItem(it.identifier, true) })
            val preset = RpPreset(entries, listOf(order), "test", JsonObject(emptyMap()))
            val cfg = RpConfig(enabled = true, preset = preset, world = world,
                profile = RpProfile(description = "character"))
            val result = assembleRpRequest(cfg, listOf(input))
            val lore = result.messages.filterIndexed { i, _ -> result.sources[i].startsWith("世界书 · ") }
            assertEquals(((0 until 18).toList() + 20).map { "lore-$it" }, lore.map { it.toText() })
            assertTrue(lore.all { it.role == expectedRole && it.isSynthetic })
            assertEquals(listOf("character") + lore.map { it.toText() } + "keyword-20", result.messages.map { it.toText() })
            assertEquals(input, result.messages.last())
            val blockedPreset = preset.copy(orders = listOf(order.copy(items =
                order.items.map { if (it.identifier == "worldInfoAfter") it.copy(enabled = false) else it })))
            val blocked = assembleRpRequest(cfg.copy(preset = blockedPreset), listOf(input))
            assertTrue(blocked.sources.none { it.startsWith("世界书 · ") })
            assertTrue(blocked.warnings.any { "worldInfoAfter" in it && "未发送" in it })
            val invalidPreset = preset.copy(entries = entries.map {
                if (it.identifier == "worldInfoAfter") it.copy(role = "tool") else it
            })
            val invalid = assembleRpRequest(cfg.copy(preset = invalidPreset), listOf(input))
            assertTrue(invalid.sources.none { it.startsWith("世界书 · ") })
            assertTrue(invalid.warnings.any { "角色 tool" in it && "未发送" in it })
        }
    }

    @Test fun contiguousOrdinaryTextSplitsMatchOneLogicalRunNotBoundaries() = runBlocking {
        val keyword = "蓝伞20号"
        val book = RpWorld("fixture", listOf(WorldRow("row", "hit", listOf(keyword), false, true, false)))
        val cfg = RpConfig(enabled = true, world = book)
        suspend fun hit(vararg messages: UIMessage): Boolean {
            val result = assembleRpRequest(cfg, messages.toList())
            for (message in messages) assertTrue(result.messages.contains(message))
            return result.messages.any { it.isSynthetic && it.toText() == "hit" }
        }
        fun message(vararg parts: UIMessagePart) = UIMessage.user("").copy(parts = parts.toList())
        for (split in 0..keyword.length) {
            val first = UIMessagePart.Text(keyword.take(split))
            val second = UIMessagePart.Text(keyword.drop(split))
            assertTrue(hit(message(first, second)))
            if (split in 1 until keyword.length) {
                assertFalse(hit(message(first), message(second)))
                assertFalse(hit(message(first, UIMessagePart.Reasoning("opaque"), second)))
                assertFalse(hit(message(first, UIMessagePart.Image("opaque"), second)))
                assertFalse(hit(message(first, UIMessagePart.Tool("id", "synthetic", "{}"), second)))
                assertFalse(hit(message(first, second.copy(metadata = JsonObject(mapOf("source" to JsonPrimitive("other")))))))
                assertFalse(hit(message(first.copy(metadata = JsonObject(emptyMap())), second)))
            }
        }
        // Arbitrary splitting must not increase the 131072 UTF-16-character scan suffix.
        val recent = "x".repeat(131072)
        assertFalse(hit(message(UIMessagePart.Text(keyword + recent))))
        assertFalse(hit(message(UIMessagePart.Text(keyword), UIMessagePart.Text(recent))))
        assertTrue(hit(message(UIMessagePart.Text(recent), UIMessagePart.Text(keyword))))
        assertTrue(hit(message(*("x".repeat(140) + keyword).map { UIMessagePart.Text(it.toString()) }.toTypedArray())))
    }

    @Test fun neutralCharacterFilterIsAcceptedAndActiveFilterIsNotDowngraded() = runBlocking {
        val raw = """{"entries":{
            "0":{"uid":0,"key":["蓝伞"],"keysecondary":[],"content":"HIT","constant":false,"selective":true,
                "disable":false,"position":4,"depth":1,"role":1,"outletName":"","ignoreBudget":false,"triggers":[],
                "characterFilter":{"isExclude":false,"names":[],"tags":[]}},
            "1":{"key":["蓝伞"],"content":"FILTERED","characterFilter":{"isExclude":false,"names":["A"],"tags":[]}},
            "2":{"key":["蓝伞"],"content":"AUTHOR","position":3}
        }}"""
        val draft = parse(raw)
        assertEquals(3, draft.book.rows.size)
        assertTrue(draft.skipped.isEmpty())
        val input = UIMessage.user("蓝伞")
        val messages = assembleRpRequest(RpConfig(enabled = true, world = draft.book), listOf(input)).messages
        assertEquals(listOf("AUTHOR", "HIT", "蓝伞"), messages.takeLast(3).map { it.toText() })
        assertFalse(messages.any { it.toText() == "FILTERED" })
        assertEquals(MessageRole.USER, messages[messages.lastIndex - 1].role)
        assertTrue("FILTERED" in draft.book.original.toString())
    }

    @Test fun macroExpansionBudgetIsObservableAndRecoveryIsDeterministic() {
        val rows = listOf(
            WorldRow("unknown", "日记{{日期}}", emptyList(), true, true, false),
            WorldRow("greeting", "你好{{user}}", emptyList(), true, true, false),
            WorldRow("memo", "永远记得", emptyList(), true, true, false),
        )
        val book = RpWorld("fixture", rows, characterBudget = 7)
        fun resolve(profile: RpProfile, value: RpWorld = book): Pair<List<String>, Set<String>> {
            val warnings = linkedSetOf<String>()
            return value.resolve(emptyList(), profile, warnings) { true }.map { it.second } to warnings
        }
        val (short, warning) = resolve(RpProfile(user = "林"))
        assertEquals(listOf("你好林", "永远记得"), short)
        assertTrue(warning.any { "unknown" in it && "不支持的宏 日期" in it })
        val (long, overflow) = resolve(RpProfile(user = "🍊"))
        assertEquals(listOf("你好🍊"), long)
        assertTrue(overflow.any { "memo" in it && "展开后 4，剩余 3；UTF-16" in it })
        assertEquals(short, resolve(RpProfile(user = "林")).first)
        val literal = rows[0].copy(text = "日记\\{{日期}}")
        assertEquals(listOf("日记{{日期}}"), resolve(RpProfile(), book.copy(rows = listOf(literal), characterBudget = 32)).first)
    }

    @Test fun cardSystemAndPostHistoryPromptsAreOptInAndReplaceOnlyCompatibleEnabledSlots() = runBlocking {
        val card = RpCardImporter.importCard("""{"spec":"chara_card_v2","spec_version":"2.0","data":{
            "name":"Guide","description":"card","first_mes":"hello",
            "system_prompt":"CARD_SYS {{char}}","post_history_instructions":"CARD_PHI {{user}}"
        }}""".toByteArray())
        val entries = listOf(
            RpEntry("main", "Base system", content = "BASE_SYS"),
            RpEntry("chatHistory", "History", marker = true),
            RpEntry("jailbreak", "Base suffix", content = "BASE_PHI"),
        )
        val order = RpOrder("test", entries.map { RpOrderItem(it.identifier, true) })
        val preset = RpPreset(entries, listOf(order), "test", JsonObject(emptyMap()))
        val input = UIMessage.user("story")
        val cfg = RpConfig(enabled = true, preset = preset, profile = RpProfile(user = "Player")).withCard(card)
        val disabled = assembleRpRequest(cfg, listOf(input))
        assertEquals(listOf("BASE_SYS", "story", "BASE_PHI"), disabled.messages.map { it.toText() })
        assertTrue(disabled.warnings.any { "system_prompt 未授权" in it })
        val enabled = cfg.copy(useCardSystemPrompt = true, useCardPostHistoryInstructions = true)
        val applied = assembleRpRequest(enabled, listOf(input))
        assertEquals(listOf("CARD_SYS Guide", "story", "CARD_PHI Player"), applied.messages.map { it.toText() })
        assertEquals(listOf(MessageRole.SYSTEM, MessageRole.USER, MessageRole.SYSTEM), applied.messages.map { it.role })
        assertEquals(input, applied.messages[1])
        assertTrue(applied.sources.first().contains("覆盖 Base system"))
        assertTrue(applied.sources.last().contains("覆盖 Base suffix"))
        val oneOff = assembleRpRequest(enabled.copy(useCardPostHistoryInstructions = false), listOf(input))
        assertEquals(listOf("CARD_SYS Guide", "story", "BASE_PHI"), oneOff.messages.map { it.toText() })
        val incompatible = preset.copy(entries = entries.map {
            if (it.identifier == "main") it.copy(role = "user") else it
        }, orders = listOf(order.copy(items = order.items.map {
            if (it.identifier == "jailbreak") it.copy(enabled = false) else it
        })))
        val blocked = assembleRpRequest(enabled.copy(preset = incompatible), listOf(input))
        assertEquals(listOf("BASE_SYS", "story"), blocked.messages.map { it.toText() })
        assertEquals(MessageRole.USER, blocked.messages.first().role)
        assertTrue(blocked.warnings.any { "system_prompt" in it && "不额外发送" in it })
        assertTrue(blocked.warnings.any { "post_history_instructions" in it && "不额外发送" in it })
        val fallback = assembleRpRequest(enabled.copy(preset = null), listOf(input))
        assertEquals("CARD_SYS Guide", fallback.messages[fallback.messages.indexOf(input) - 1].toText())
        assertEquals("CARD_PHI Player", fallback.messages.last().toText())
        assertEquals(1, fallback.messages.count { it.toText() == "CARD_SYS Guide" })
        assertEquals(1, fallback.messages.count { it.toText() == "CARD_PHI Player" })
        assertTrue(fallback.sources.count { "角色卡 · " in it && "追加" in it } == 2)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(enabled))
        assertTrue(restored.useCardSystemPrompt && restored.useCardPostHistoryInstructions)
        assertFalse(restored.withCard(card).useCardSystemPrompt)
        assertFalse(restored.withCard(card).useCardPostHistoryInstructions)
        assertFalse(Json.decodeFromString<RpConfig>("{}").useCardSystemPrompt)
        val oversizedCard = RpCardImporter.importCard("""{"name":"Oversized","system_prompt":"{{description}}{{description}}{{description}}{{description}}"}""".toByteArray())
        val oversized = cfg.withCard(oversizedCard).copy(useCardSystemPrompt = true,
            profile = RpProfile(description = "x".repeat(10000)))
        val recovered = assembleRpRequest(oversized, listOf(input))
        assertEquals(listOf("BASE_SYS", "story", "BASE_PHI"), recovered.messages.map { it.toText() })
        assertTrue(recovered.warnings.any { "展开超过 32000" in it && "未发送" in it })
    }

    @Test fun editorWindowReservesOnlyTheEffectiveOutputLimit() {
        // RpEditor computes this before a book has even been selected.
        val empty = RpConfig()
        assertEquals(9000, empty.worldInputWindow(10000, null))
        assertEquals(null, empty.worldInputWindow(null, 500))
        assertEquals(null, empty.worldInputWindow(1, null))
        assertEquals(1, empty.worldInputWindow(128, 1000))
        val preset = RpPreset(emptyList(), emptyList(),
            source = JsonObject(mapOf("openai_max_tokens" to JsonPrimitive(1200))))
        val draft = empty.copy(preset = preset, extensions = RpExtensions(presetSampling = true))
        assertEquals(8000, draft.worldInputWindow(10000, 2000))
        val active = draft.copy(enabled = true)
        assertEquals(8800, active.worldInputWindow(10000, null))
        assertEquals(8800, active.worldInputWindow(10000, 2000))
        assertEquals(9500, active.worldInputWindow(10000, 500))
        assertEquals(8000, active.copy(extensions = RpExtensions()).worldInputWindow(10000, 2000))
        assertEquals(null, active.worldInputWindow(null, 500))
    }

    @Test fun previewAndRequestUseTheSameWindowForCyclicAndDeepBooks() = runBlocking {
        val book = parse("""{"recursive_scanning":true,"max_recursion_steps":10000,"entries":[
            {"keys":["alpha"],"content":"beta"},
            {"keys":["beta"],"content":"alpha"},
            {"keys":["alpha"],"content":"far","position":4,"depth":10000}
        ]}""").book.copy(budgetMode = WorldBudgetMode.CONTEXT_PERCENT, contextPercent = 25)
        val draft = RpConfig(enabled = true, world = book)
        val window = draft.worldInputWindow(10000, 2000)
        val preview = checkNotNull(book.activationBudget(window))
        assertEquals(2000, preview.tokens)
        val report = assembleRpRequest(draft, listOf(UIMessage.user("alpha")), worldContextTokens = window)
        assertEquals(preview, report.worldBudget?.budget)
        assertEquals(2, report.worldBudget?.activeEntries)
        assertEquals(1, report.messages.count { it.toText() == "beta" })
        assertTrue(report.messages.none { it.toText() == "far" })
        assertEquals(3, book.rows.size)
    }

    @Test fun newBudgetModesUseModelInputWindowRatherThanLegacyCharacterCap() = runBlocking {
        val input = UIMessage.user("story")
        val row = WorldRow("long", "字".repeat(5000), emptyList(), true, true, false)
        val legacy = RpWorld("fixture", listOf(row))
        assertEquals(WorldBudgetMode.LEGACY, Json.decodeFromString<RpWorld>(Json.encodeToString(legacy)).budgetMode)
        assertTrue(RpAssembler.assemble(RpConfig(enabled = true, world = legacy), listOf(input)).sources.none { it.startsWith("世界书 · ") })
        assertEquals(9000, worldInputWindow(10000, 1000))
        assertEquals(991808, worldInputWindow(1000000, null))
        val fixed = legacy.copy(budgetMode = WorldBudgetMode.FIXED_TOKENS, tokenBudget = 6000)
        val cfg = RpConfig(enabled = true, world = fixed)
        val active = assembleRpRequest(cfg, listOf(input), worldContextTokens = cfg.worldInputWindow(10000, 1000))
        assertEquals(1, active.worldBudget?.activeEntries)
        assertEquals(5000, active.worldBudget?.estimatedTokensUsed)
        assertEquals(6000, active.worldBudget?.budget?.tokens)
        assertEquals(1, active.messages.count { it.toText() == row.text })
        assertFalse(checkNotNull(active.worldBudget).overflow)
        val clamped = assembleRpRequest(cfg, listOf(input), worldContextTokens = 4999)
        assertTrue(checkNotNull(clamped.worldBudget).overflow)
        assertEquals(4999, clamped.worldBudget?.budget?.tokens)
        assertTrue(clamped.sources.none { it.startsWith("世界书 · ") })
        assertEquals(listOf(row), cfg.world!!.rows)
        // Missing model, invalid percent or negative budget never fabricate an activation.
        val missing = assembleRpRequest(cfg, listOf(input))
        assertTrue(missing.warnings.any { "模型输入窗口未知" in it })
        val invalid = fixed.copy(budgetMode = WorldBudgetMode.CONTEXT_PERCENT, contextPercent = 101)
        assertTrue(assembleRpRequest(cfg.copy(world = invalid), listOf(input), worldContextTokens = 9000).sources.none { it.startsWith("世界书 · ") })
        val percentage = invalid.copy(contextPercent = 100, tokenBudget = null)
        val recovered = assembleRpRequest(cfg.copy(world = percentage), listOf(input), worldContextTokens = 6000)
        assertEquals(5000, recovered.worldBudget?.estimatedTokensUsed)
        assertFalse(checkNotNull(recovered.worldBudget).overflow)
        val restored = Json.decodeFromString<RpWorld>(Json.encodeToString(percentage.copy(overflowAlert = true)))
        assertEquals(WorldBudgetMode.CONTEXT_PERCENT, restored.budgetMode)
        assertEquals(100, restored.contextPercent)
        assertTrue(restored.overflowAlert)
        assertEquals(Int.MAX_VALUE, fixed.copy(tokenBudget = Int.MAX_VALUE).activationBudget(Int.MAX_VALUE)?.tokens)
    }

    @Test fun flexibleBudgetConstantPriorityAndOverflowStopsButRetainsAllRows() = runBlocking {
        val rows = listOf(
            WorldRow("low", "低".repeat(10), emptyList(), true, true, false, insertionOrder = 1),
            WorldRow("high", "高".repeat(10), emptyList(), true, true, false, insertionOrder = 100),
            WorldRow("conditional", "词".repeat(10), listOf("gate"), false, true, false, insertionOrder = 200),
        )
        val book = RpWorld("fixture", rows, budgetMode = WorldBudgetMode.CONTEXT_PERCENT, contextPercent = 25)
        val input = UIMessage.user("gate")
        suspend fun send(value: RpWorld, window: Int) = assembleRpRequest(RpConfig(enabled = true, world = value), listOf(input), worldContextTokens = window)
        val limited = send(book, 40)
        val usage = checkNotNull(limited.worldBudget)
        assertEquals(10, usage.budget.tokens)
        assertEquals(1, usage.activeEntries)
        assertTrue(usage.overflow)
        assertEquals(listOf("高".repeat(10)), limited.messages.filterIndexed { i, _ -> limited.sources[i].startsWith("世界书 · ") }.map { it.toText() })
        assertTrue(limited.warnings.any { "预算溢出" in it && "保存内容不变" in it })
        assertEquals(3, book.rows.size)
        val capped = send(book.copy(tokenBudget = 5), 1000)
        assertEquals(5, capped.worldBudget?.budget?.tokens)
        assertEquals(0, capped.worldBudget?.activeEntries)
        val all = send(book, 400)
        assertEquals(3, all.worldBudget?.activeEntries)
        assertFalse(checkNotNull(all.worldBudget).overflow)
        val entriesOnly = send(book.copy(maxActiveEntries = 1), 400)
        assertEquals(1, entriesOnly.worldBudget?.activeEntries)
        assertTrue(checkNotNull(entriesOnly.worldBudget).overflow)
    }

    @Test fun realFileImportStoresLargeBooksAndKeywordAliasesWithoutForcingActivation() = runBlocking {
        val literalKeys = (0 until 20).map { "key-$it-" + "A".repeat(90) }
        val longText = "背景".repeat(5000)
        val constantRows = (0 until 601).map { i ->
            JsonObject(mapOf("content" to JsonPrimitive("a"), "constant" to JsonPrimitive(true), "name" to JsonPrimitive("row$i")))
        }
        val longRow = JsonObject(mapOf("key" to JsonArray(literalKeys.map(::JsonPrimitive)),
            "content" to JsonPrimitive(longText), "api_key" to JsonPrimitive("private-world-secret")))
        val raw = JsonObject(mapOf("entries" to JsonArray(constantRows + longRow)))
        val draft = WorldImporter.parseFile(raw.toString().encodeToByteArray(), "fixture")
        assertEquals(602, draft.book.rows.size)
        assertEquals(0, draft.skipped.size)
        assertEquals(WorldBudgetMode.CONTEXT_PERCENT, draft.book.budgetMode)
        assertEquals(null, draft.book.maxActiveEntries)
        assertEquals(literalKeys, draft.book.rows.last().keys)
        assertEquals(longText, draft.book.rows.last().text)
        assertFalse("private-world-secret" in draft.book.original.toString())
        assertEquals(JsonArray(literalKeys.map(::JsonPrimitive)),
            ((draft.book.original!!["entries"] as JsonArray).last() as JsonObject)["key"])
        val cfg = RpConfig(enabled = true, world = draft.book.copy(budgetMode = WorldBudgetMode.FIXED_TOKENS, tokenBudget = 700))
        val result = assembleRpRequest(cfg, listOf(UIMessage.user("unrelated")), worldContextTokens = 1000)
        assertEquals(601, result.worldBudget?.activeEntries)
        assertEquals(602, cfg.world!!.rows.size)
        assertFalse(checkNotNull(result.worldBudget).overflow)
        val sendLong = assembleRpRequest(cfg.copy(world = cfg.world!!.copy(tokenBudget = 20000)),
            listOf(UIMessage.user(literalKeys.first())), worldContextTokens = 30000)
        assertEquals(602, sendLong.worldBudget?.activeEntries)
        assertEquals(1, sendLong.messages.count { it.toText() == longText })
        assertThrows(IllegalArgumentException::class.java) {
            WorldImporter.parseFile(ByteArray(WorldResources.MAX_FILE_BYTES + 1), "too large")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorldImporter.parse(JsonObject(mapOf("entries" to JsonArray(List(WorldResources.MAX_STORED_ENTRIES + 1) { JsonObject(emptyMap()) }))), "too many")
        }
        assertEquals(602, draft.book.rows.size)
        val excessiveKeys = JsonArray(List(WorldResources.MAX_KEYS_PER_ROW + 1) { JsonPrimitive("key-$it") })
        val excessive = WorldImporter.parseForBinding(JsonObject(mapOf("entries" to JsonArray(listOf(
            JsonObject(mapOf("content" to JsonPrimitive("retained"), "key" to excessiveKeys)),
        )))), "too many keys")
        assertTrue(excessive.book.rows.isEmpty())
        assertTrue(excessive.skipped.any { "关键词超过存储安全上限" in it })
        assertEquals(excessiveKeys, ((excessive.book.original!!["entries"] as JsonArray).single() as JsonObject)["key"])
    }

    @Test fun embeddedKeywordArraysSurviveCredentialRedactionAndWrapperConsumesFlexibleBudget() = runBlocking {
        val raw = """{"name":"Guide","character_book":{"entries":[
            {"key":["port"],"content":"ABCD"},
            {"key":"scalar-secret","api_key":"private-secret","content":"never"}
        ]}}"""
        val card = RpCardImporter.importCard(raw.toByteArray())
        val book = WorldImporter.parseForBinding(checkNotNull(card.embeddedBook), "embedded").book
        assertEquals(listOf("port"), book.rows.single().keys)
        assertFalse("scalar-secret" in card.source.toString())
        assertFalse("private-secret" in card.source.toString())
        val preset = basicRpPreset().copy(source = JsonObject(mapOf("wi_format" to JsonPrimitive("<{0}>"))))
        val cfg = RpConfig(enabled = true, preset = preset,
            world = book.copy(budgetMode = WorldBudgetMode.FIXED_TOKENS, tokenBudget = 1)).withCard(card)
        val input = UIMessage.user("port")
        val blocked = assembleRpRequest(cfg, listOf(input), worldContextTokens = 100)
        assertTrue(checkNotNull(blocked.worldBudget).overflow)
        assertTrue(blocked.messages.none { it.toText() == "<ABCD>" })
        val admitted = assembleRpRequest(cfg.copy(world = cfg.world!!.copy(tokenBudget = 2)), listOf(input), worldContextTokens = 100)
        assertEquals(2, admitted.worldBudget?.estimatedTokensUsed)
        assertEquals(1, admitted.messages.count { it.toText() == "<ABCD>" })
        assertEquals(1, book.rows.size)
    }

    private fun png(text: String): ByteArray {
        val output = ByteArrayOutputStream()
        val stream = DataOutputStream(output)
        stream.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            val typeBytes = type.toByteArray()
            stream.writeInt(data.size)
            stream.write(typeBytes)
            stream.write(data)
            stream.writeInt(CRC32().apply { update(typeBytes); update(data) }.value.toInt())
        }
        chunk("IHDR", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0))
        chunk("tEXt", "chara\u0000".toByteArray() + Base64.getEncoder().encode(text.toByteArray()))
        chunk("IEND", byteArrayOf())
        return output.toByteArray()
    }

    @Test fun cardDepthPositionAliasPreservesRoleAndDoesNotActivateDisabledOrUnmatchedRows() = runBlocking {
        val root = Json.parseToJsonElement("""
            {"entries":[
              {"name":"before","content":"BEFORE","position":"before_char","constant":true},
              {"name":"after","content":"AFTER","position":"after_char","constant":true},
              {"name":"depth-user","content":"DEPTH USER","position":"at_depth","depth":0,"role":1,"constant":true},
              {"name":"numeric-assistant","content":"DEPTH ASSISTANT","position":4,"depth":0,"role":2,"constant":true},
              {"name":"disabled","content":"DO NOT SEND","position":"at_depth","depth":0,"role":1,"constant":true,"enabled":false},
              {"name":"unmatched","content":"UNMATCHED","position":"at_depth","depth":0,"role":1,"keys":["not-in-history"]}
            ]}
        """.trimIndent()).jsonObject
        val bound = WorldImporter.parseForBinding(root, "synthetic aliases")
        assertTrue(bound.skipped.isEmpty())
        assertEquals(listOf(1, 2, 1, 1), bound.book.rows.filter { it.depth == 0 }.map { it.role })
        val entries = listOf(
            RpEntry("worldInfoBefore", "Before", marker = true),
            RpEntry("charDescription", "Character", marker = true),
            RpEntry("worldInfoAfter", "After", marker = true),
            RpEntry("chatHistory", "History", marker = true),
        )
        val preset = RpPreset(entries, listOf(RpOrder("test", entries.map { RpOrderItem(it.identifier, true) })),
            "test", JsonObject(emptyMap()))
        val result = assembleRpRequest(RpConfig(enabled = true, preset = preset, world = bound.book,
            profile = RpProfile(description = "CHARACTER")), listOf(UIMessage.user("hello")), worldContextTokens = 128000)
        val text = result.messages.map { it.toText() }
        assertTrue(text.indexOf("BEFORE") in 0 until text.indexOf("CHARACTER"))
        assertTrue(text.indexOf("AFTER") > text.indexOf("CHARACTER"))
        assertEquals(MessageRole.USER, result.messages.single { it.toText() == "DEPTH USER" }.role)
        assertEquals(MessageRole.ASSISTANT, result.messages.single { it.toText() == "DEPTH ASSISTANT" }.role)
        assertFalse("DO NOT SEND" in text)
        assertFalse("UNMATCHED" in text)
    }

}
