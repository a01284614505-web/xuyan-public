package me.rerere.rikkahub.data.rp

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.withRpConfig
import me.rerere.rikkahub.data.model.selectBranch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/** Synthetic card only; no third-party text. Not executed by the source-only task. */
class RpCardTest {
    @Test
    fun bookstoreCardOpensOfflineAndSurvivesConfigRoundTrip() {
        val bytes = checkNotNull(javaClass.getResource("/rp/rp-synthetic-role-card.json")).readBytes()
        val card = RpCardImporter.importCard(bytes)
        val config = RpConfig(enabled = true).withCard(card).copy(openingIndex = 1)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(config))
        assertEquals("欢迎。你要找地图，还是一本适合在雨天读的小说？", restored.openingMessage())
        assertTrue(RpAssembler.assemble(restored, listOf(UIMessage.user("你好"))).messages.any {
            "初秋的虚构书店" in it.toText()
        })
    }

    private val fixture = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"向导","description":"描述","personality":"性格","scenario":"场景","persona":"旅人身份","first_mes":"欢迎 {{user}}","alternate_greetings":["另一开场 {{char}}","{{CHAR}} 向 {{USER}} 问好"],"mes_example":"<START>\n{{user}}: 问路\n{{char}}: 示例回答","extensions":{"depth_prompt":{"prompt":"深度注","depth":4},"regex_scripts":[]},"system_prompt":"覆盖指令","character_book":{"entries":[]},"future_field":{"value":42}}}"""
    private fun card() = RpCardImporter.importCard(fixture.toByteArray())

    @Test
    fun preservesSourceAndReportsDependenciesWhileBasicFieldsReachRequest() {
        val card = card()
        assertTrue(card.source.toString().contains("future_field"))
        assertTrue(card.source.toString().contains("深度注"))
        assertTrue(card.warnings.any { it.contains("覆盖语义") })
        assertTrue(card.warnings.any { it.contains("世界书") })
        assertTrue(card.warnings.any { it.contains("正则") })
        val rp = RpConfig(enabled = true, profile = RpProfile(user = "旅人")).withCard(card)
        val input = UIMessage.user("当前输入")
        val result = RpAssembler.assemble(rp, listOf(input))
        listOf("描述", "性格", "场景", "旅人身份", "示例回答").forEach { text ->
            assertTrue(result.messages.any { it.toText().contains(text) })
        }
        assertEquals(1, result.messages.count { it.id == input.id })
        assertFalse(result.messages.any { it.toText().contains("覆盖指令") })
        assertEquals(rp, Json.decodeFromString<RpConfig>(Json.encodeToString(rp)))
    }

    @Test
    fun openingIsOnceOnlyAndSwitchingCardOrRestoringOldEmptyConversationDoesNotRewriteHistory() {
        val rp = RpConfig(enabled = true, profile = RpProfile(user = "旅人")).withCard(card()).copy(openingIndex = 1)
        val fresh = Conversation(assistantId = Uuid.random(), messageNodes = emptyList(), newConversation = true, config = ConversationConfig()).withRpConfig(rp)
        assertEquals(1, fresh.messageNodes.size)
        val node = fresh.messageNodes.single()
        assertEquals(listOf("欢迎 旅人", "另一开场 向导", "向导 向 旅人 问好"), node.messages.map { it.toText() })
        assertEquals(node.messages.size, node.messages.map { it.id }.distinct().size)
        assertTrue(node.messages.all { it.isSynthetic })
        assertEquals(1, node.selectIndex)
        assertEquals("另一开场 向导", fresh.currentMessages.single().toText())
        assertEquals(rp.openingMessage(), fresh.currentMessages.single().toText())
        assertTrue(fresh.config!!.rpOpeningConsumed)
        val changed = rp.copy(card = card().copy(firstMessage = "新卡开场"), openingIndex = 0)
        assertEquals(fresh.messageNodes, fresh.withRpConfig(changed).messageNodes)
        val cleared = fresh.copy(messageNodes = emptyList()).withRpConfig(changed)
        assertTrue(cleared.currentMessages.isEmpty())
        val old = Conversation(assistantId = Uuid.random(), messageNodes = emptyList(), config = ConversationConfig()).withRpConfig(rp)
        assertTrue(old.currentMessages.isEmpty())
    }

    @Test
    fun alternativesAndSelectionSurviveSerializationAndUseExistingBranchSwitching() {
        val rp = RpConfig(enabled = true, profile = RpProfile(user = "旅人")).withCard(card()).copy(openingIndex = 2)
        val fresh = Conversation(assistantId = Uuid.random(), messageNodes = emptyList(), newConversation = true, config = ConversationConfig()).withRpConfig(rp)
        val restored = Json.decodeFromString<Conversation>(Json.encodeToString(fresh))
        assertFalse(restored.newConversation)
        assertEquals(fresh.messageNodes, restored.messageNodes)
        assertEquals(2, restored.config!!.rp.openingIndex)
        assertEquals("向导 向 旅人 问好", restored.currentMessages.single().toText())
        assertEquals(restored.messageNodes, restored.withRpConfig(rp).messageNodes)
        val history = restored.updateCurrentMessages(restored.currentMessages + UIMessage.user("继续"))
        val switched = history.selectBranch(history.messageNodes.first().id, 0)
        assertEquals(listOf("欢迎 旅人", "继续"), switched.currentMessages.map { it.toText() })
        assertEquals(history.messageNodes.drop(1), switched.messageNodes.drop(1))
        assertEquals(switched.messageNodes, switched.withRpConfig(rp).messageNodes)
    }

    @Test
    fun blankOpeningsAreRetainedInCardButDoNotCreateEmptyBranchesOrLoseSelection() {
        val rp = RpConfig(enabled = true, profile = RpProfile(user = "旅人")).withCard(card().copy(
            firstMessage = " ", alternateGreetings = listOf("{{char}}", "", "{{user}}", "{{user}}"),
        ))
        val empty = Conversation(assistantId = Uuid.random(), messageNodes = emptyList(), newConversation = true, config = ConversationConfig())
        val blank = empty.withRpConfig(rp.copy(openingIndex = 0)) // Explicitly select the blank entry after automatic fallback.
        assertTrue(blank.messageNodes.isEmpty())
        assertFalse(blank.config!!.rpOpeningConsumed)
        assertEquals(rp.card, blank.config!!.rp.card)
        val selected = blank.withRpConfig(rp.copy(openingIndex = 3))
        assertEquals(listOf("向导", "旅人", "旅人"), selected.messageNodes.single().messages.map { it.toText() })
        assertEquals(1, selected.messageNodes.single().selectIndex)
        assertEquals(3, selected.config!!.rp.openingIndex)
        assertEquals("旅人", selected.currentMessages.single().toText())
        assertTrue(empty.withRpConfig(rp.copy(openingIndex = 99)).messageNodes.isEmpty())
        assertTrue(empty.withRpConfig(rp.copy(enabled = false, openingIndex = 1)).messageNodes.isEmpty())
        assertTrue(empty.withRpConfig(rp.copy(card = rp.card!!.copy(alternateGreetings = listOf("", "  ")))).messageNodes.isEmpty())
        // Existing/imported history is authoritative even before the opening has been consumed.
        val history = empty.updateCurrentMessages(listOf(UIMessage.user("已有历史")))
        assertEquals(history.messageNodes, history.withRpConfig(rp.copy(openingIndex = 1)).messageNodes)
    }

    @Test
    fun pngAndJsonAgreeAndRejectEmptyCorruptOrOversizeData() {
        val bytes = png(fixture)
        assertEquals(card(), RpCardImporter.importCard(bytes))
        assertThrows(IllegalArgumentException::class.java) { RpCardImporter.importCard(byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { RpCardImporter.importCard(ByteArray(RpCardImporter.MAX_FILE_BYTES + 1)) }
        assertThrows(IllegalArgumentException::class.java) { RpCardImporter.importCard("{}".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { RpCardImporter.importCard(bytes.copyOf(bytes.size - 1)) }
        val corrupt = bytes.copyOf().apply { this[20] = (this[20].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { RpCardImporter.importCard(corrupt) }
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
}
