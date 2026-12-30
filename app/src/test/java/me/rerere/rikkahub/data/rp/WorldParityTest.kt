package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.withChatKnowledge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WorldParityTest {
    private fun preset(vararg entries: RpEntry): RpPreset {
        val order = RpOrder("test", entries.map { RpOrderItem(it.identifier, true) })
        return RpPreset(entries.toList(), listOf(order), order.id, JsonObject(emptyMap()))
    }

    private val history = RpEntry("chatHistory", "history", marker = true)

    @Test fun embeddedScoringSourcesDelayedLevelsAndBranchReplay() = runBlocking {
        val raw = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Nia","tags":["crew"],"creator_notes":"harbor",
          "character_book":{"scan_depth":1,"recursive_scanning":true,"max_recursion_steps":8,"entries":[
            {"keys":["/bell[0-9]+/i","harbor"],"content":"anchor","insertion_order":30,
              "extensions":{"match_creator_notes":true,"group":"boat, shore","use_group_scoring":true,
                "characterFilter":[{"type":"tag","name":"crew","state":"required"},
                {"type":"character","name":"Nia","state":"oneOf"}]}},
            {"keys":["bell7"],"content":"wrong","insertion_order":90,
              "extensions":{"group":"boat","use_group_scoring":true,"group_override":true}},
            {"keys":["anchor"],"content":"rope","insertion_order":20,
              "extensions":{"delay_until_recursion":1,"position":4,"depth":1,"role":2}},
            {"keys":["rope"],"content":"dock","insertion_order":10,
              "extensions":{"delay_until_recursion":3,"position":4,"depth":0,"role":1}},
            {"keys":["bell"],"content":"partial","extensions":{"match_whole_words":true}},
            {"constant":true,"content":"excluded","characterFilter":{"names":["Nia"],"isExclude":true}}
          ]}}}"""
        val card = RpCardImporter.importCard(raw.encodeToByteArray())
        val draft = WorldImporter.parseForBinding(checkNotNull(card.embeddedBook), "embedded")
        assertTrue(draft.skipped.toString(), draft.skipped.isEmpty())
        val cfg = RpConfig(true, preset(history), world = draft.book).withCard(card)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(cfg))
        val long = UIMessage.user("BELL7 " + "x".repeat(9000))
        for (c in listOf(cfg, restored, cfg)) {
            val result = assembleRpRequest(c, listOf(long), worldContextTokens = 4096)
            assertEquals(listOf("anchor", "rope", long.toText(), "dock"), result.messages.map { it.toText() })
            assertEquals(listOf(MessageRole.SYSTEM, MessageRole.ASSISTANT, MessageRole.USER, MessageRole.USER),
                result.messages.map { it.role })
            assertEquals(3, result.worldBudget?.activeEntries)
            assertTrue(result.warnings.any { "#2" in it && "同组" in it })
            assertTrue(result.warnings.any { "#6" in it && "筛选" in it })
            assertFalse(result.messages.any { "harbor" in it.toText() })
            val other = UIMessage.user("quiet")
            // Removing the card removes the matching tag and scan source on this branch.
            val branch = assembleRpRequest(c.copy(card = null), listOf(other), worldContextTokens = 4096)
            assertEquals(listOf(other), branch.messages)
        }
    }

    @Test fun anchorsAndOutletWrapHistoryOnceAndLeaveOriginalLazy() = runBlocking {
        val raw = """{"name":"Nia","mes_example":"sample","post_history_instructions":"after {{original}}",
          "character_book":{"entries":[
            {"constant":true,"position":2,"content":"above"},
            {"constant":true,"position":3,"content":"below"},
            {"constant":true,"position":5,"content":"first"},
            {"constant":true,"position":6,"content":"last"},
            {"constant":true,"position":7,"content":"red","extensions":{"outlet_name":"color"}},
            {"constant":true,"position":7,"content":"blue","extensions":{"outlet_name":"color"}}
          ]}}"""
        val card = RpCardImporter.importCard(raw.encodeToByteArray())
        val book = WorldImporter.parseForBinding(checkNotNull(card.embeddedBook), "embedded").book
        val layout = preset(RpEntry("custom", "custom", content = "<{{outlet::color}}>"),
            RpEntry("dialogueExamples", "examples", marker = true), history,
            RpEntry("jailbreak", "suffix", content = "base"))
        val config = RpConfig(true, layout, world = book).withCard(card).copy(useCardPostHistoryInstructions = true)
        val input = UIMessage.user("now")
        val result = assembleRpRequest(config, listOf(input), worldContextTokens = 4096)
        assertEquals(listOf("<blue\nred>", "first", "对话示例（仅作风格参考，不是当前对话历史）：\nsample",
            "last", "above\nbelow", "now", "after base"), result.messages.map { it.toText() })
        assertEquals(input, result.messages[5])
        assertTrue(result.messages.filter { it != input }.all { it.isSynthetic && it.role == MessageRole.SYSTEM })
    }

    @Test fun minimumDepthAndIgnoreBudgetAcrossBothRequestPaths() = runBlocking {
        val raw = """{"scan_depth":1,"min_activations":1,"token_budget":1,"entries":[
            {"keys":["early"],"content":"too large","order":300},
            {"keys":["early"],"content":"no","order":200},
            {"keys":["early"],"content":"yes","order":100,"ignoreBudget":true,"position":4,"depth":1,"role":2},
            {"keys":["early"],"content":"fixed","scanDepth":1,"ignoreBudget":true}
        ]}"""
        val book = WorldImporter.parseFile(raw.encodeToByteArray(), "bound").book
        val path = listOf(UIMessage.user("early"), UIMessage.assistant("late"))
        val rp = assembleRpRequest(RpConfig(true, preset(history), world = book), path, worldContextTokens = 200)
        val ordinary = path.withChatKnowledge(book, RpProfile(), path, 200)
        for (messages in listOf(rp.messages, ordinary)) {
            assertEquals(listOf("early", "yes", "late"), messages.map { it.toText() })
            assertEquals(MessageRole.ASSISTANT, messages[1].role)
            assertTrue(messages[1].isSynthetic)
        }
        assertTrue(checkNotNull(rp.worldBudget).overflow)
        assertTrue(rp.warnings.any { "#2" in it && "停止激活" in it })
    }

    @Test fun sentinelRegexDecoratorsAndFixedDepthAreEvaluatedTogether() = runBlocking {
        val raw = """{"entries":[
            {"keys":["/new\\n\\x01old$/"],"content":"both","order":1},
            {"keys":["/new\\n\\x01old$/"],"content":"one","scanDepth":1},
            {"constant":true,"content":"@@dont_activate\nhidden"},
            {"content":"@@activate\nforced","order":2}
        ]}"""
        val draft = WorldImporter.parseFile(raw.encodeToByteArray(), "file")
        assertTrue(draft.skipped.toString(), draft.skipped.isEmpty())
        val path = listOf(UIMessage.user("old"), UIMessage.assistant("new"))
        val result = assembleRpRequest(RpConfig(true, preset(history), world = draft.book), path, worldContextTokens = 4096)
        assertEquals(listOf("both", "forced", "old", "new"), result.messages.map { it.toText() })
        assertTrue(result.warnings.any { "#3" in it && "装饰器" in it })
    }

    @Test fun boundedBranchOperationsUseSelectedPrefixAndGenerationType() = runBlocking {
        val seed = 20702
        val random = Random(seed)
        val raw = """{"scan_depth":1,"entries":[
            {"keys":["key"],"matchWholeWords":true,"sticky":2,"content":"active"},
            {"constant":true,"triggers":["regenerate"],"content":"again","order":200},
            {"keys":["/(?=bad)/"],"content":"unsafe"}
        ]}"""
        val draft = WorldImporter.parseFile(raw.encodeToByteArray(), "bound")
        assertEquals(1, draft.skipped.size)
        val cfg = RpConfig(true, preset(history), world = draft.book)
        val path = mutableListOf<UIMessage>()
        repeat(64) { step ->
            if (path.isNotEmpty() && random.nextBoolean()) path.removeAt(path.lastIndex)
            path += UIMessage.user(if (random.nextBoolean()) "key" else "monkey")
            val trigger = if (random.nextBoolean()) "normal" else "regenerate"
            var remaining = 0
            var active = false
            for (msg in path) {
                if (remaining == 0 && msg.toText() == "key") remaining = 2
                active = remaining > 0
                if (active) remaining--
            }
            val expected = listOfNotNull("active".takeIf { active }, "again".takeIf { trigger == "regenerate" })
            repeat(2) {
                val actual = assembleRpRequest(cfg, path.toList(), worldContextTokens = 4096, worldTrigger = trigger)
                assertEquals("seed=$seed step=$step", expected + path.map { it.toText() }, actual.messages.map { it.toText() })
            }
        }
    }
}
