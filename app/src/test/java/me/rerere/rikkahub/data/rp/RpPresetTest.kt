package me.rerere.rikkahub.data.rp

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.limitContext
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Self-authored fixtures only. These tests do not use the unavailable original upload. */
class RpPresetTest {
    private fun fixture() = RpImporter.importPreset(checkNotNull(javaClass.getResource("/rp/minimal-chat-completion.json")).readText())
    private fun profile() = RpProfile("旅人", "向导", "描述", "性格", "场景", "身份")

    @Test
    fun implicitBeforeCharacterSlotPrecedesPlainDescriptionPrompt() {
        val entries = listOf(
            RpEntry("intro", "Opening context", content = "intro"),
            RpEntry("description", "Description", content = "{{description}}"),
            RpEntry("chatHistory", "History", marker = true),
        )
        val preset = RpPreset(entries, listOf(RpOrder("custom", entries.map { RpOrderItem(it.identifier, true) })),
            "custom", JsonObject(emptyMap()))
        val world = RpWorld("test", listOf(WorldRow("Lore", "world", listOf("storm"), false, true, true)))
        val result = RpAssembler.assemble(
            RpConfig(enabled = true, preset = preset, profile = RpProfile(description = "character"), world = world),
            listOf(UIMessage.user("storm")),
        )
        assertEquals(listOf("intro", "world", "character", "storm"), result.messages.map { it.toText() })
    }

    @Test
    fun orderFlagsOverridePromptFlagsAndNamesDoNotIdentifyEntries() {
        val preset = fixture()
        assertEquals("100001", preset.selectedOrder)
        val history = UIMessage.user("当前输入")
        val result = RpAssembler.assemble(RpConfig(true, preset, profile()), listOf(history))
        assertEquals("向导 与 旅人。描述 / 性格 / 场景 / 身份", result.messages.first().toText())
        assertEquals(1, result.messages.count { it.id == history.id })
        assertEquals(MessageRole.ASSISTANT, result.messages[result.messages.indexOf(history) + 1].role)
        assertTrue(result.messages.last().toText().contains("{{xbgetvar::fixture.summary}}"))
        assertTrue(result.messages.any { it.toText() == "不可错位" })
        assertTrue(result.messages.indexOfFirst { it.toText() == "不可错位" } < result.messages.indexOf(history))
        assertTrue(result.warnings.any { it.contains("depth=4") })
        assertTrue(result.warnings.any { it.contains("无数据源") })
        val base = RpAssembler.assemble(RpConfig(true, preset.copy(selectedOrder = "100000"), profile()), listOf(history))
        assertEquals(listOf(history), base.messages)
    }

    @Test
    fun importingExtensionsDoesNotRetainCredentialFieldsOrApplySampling() {
        val preset = fixture()
        assertFalse(preset.source.toString().contains("fixture-secret"))
        assertTrue(preset.source.containsKey("openai_max_tokens"))
        assertTrue(preset.source.toString().contains("must never execute"))
        assertTrue(preset.importWarnings.any { it.contains("采样参数") })
        assertTrue(preset.importWarnings.any { it.contains("不执行") })
        assertTrue(RpAssembler.diagnostics(preset).any { it.contains("lastMessage") })
    }

    @Test
    fun ambiguousOrdersRequireSelectionAndRejectDuplicateIdentifiers() {
        val preset = RpImporter.importPreset("""{"prompts":[],"prompt_order":[{"character_id":1,"order":[]},{"character_id":2,"order":[]}]}""")
        assertNull(preset.selectedOrder)
        assertThrows(IllegalArgumentException::class.java) { RpAssembler.assemble(RpConfig(true, preset), emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            RpImporter.importPreset("""{"prompts":[{"identifier":"a"},{"identifier":"a"}]}""")
        }
    }

    @Test
    fun depthZeroIsAtHistoryBoundaryWithStPriorityAndRoleGrouping() {
        val entries = listOf(
            RpEntry("chatHistory", "历史", marker = true),
            RpEntry("suffix", "后置", content = "后置"),
            RpEntry("high", "高序", content = "高序", position = 1, depth = 0, injectionOrder = 200),
            RpEntry("system", "系统", content = "系统", position = 1, depth = 0),
            RpEntry("user", "用户", role = "user", content = "用户", position = 1, depth = 0),
            RpEntry("assistant", "助手", role = "assistant", content = "助手", position = 1, depth = 0),
        )
        val preset = RpPreset(entries, listOf(RpOrder("one", entries.map { RpOrderItem(it.identifier, true) })), "one", JsonObject(emptyMap()))
        val history = UIMessage.user("历史")
        val result = RpAssembler.assemble(RpConfig(true, preset), listOf(history))
        assertEquals(listOf("历史", "助手", "用户", "系统", "高序", "后置"), result.messages.map { it.toText() })
    }

    @Test
    fun historyAndReasoningArePreservedAndMacroSubstitutionIsNotRecursive() {
        val history = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(
            UIMessagePart.Reasoning("推理回传"),
            UIMessagePart.Tool("fixture-call", "fixture", "{}", output = listOf(UIMessagePart.Text("工具结果"))),
            UIMessagePart.Text("原文"),
        ))
        val preset = fixture()
        val config = RpConfig(true, preset, profile().copy(character = "{{xbgetvar::not-executed}}"))
        val result = RpAssembler.assemble(config, listOf(history))
        assertSame(history, result.messages.single { it.id == history.id })
        assertTrue(result.messages.first().toText().contains("{{xbgetvar::not-executed}}"))
        assertEquals(listOf(history), RpAssembler.assemble(config.copy(enabled = false), listOf(history)).messages)
    }

    @Test
    fun checkpointRemainsTheOnlySourceOfCompressedHistory() {
        val old = UIMessage.user("旧消息不应发送")
        val checkpoint = UIMessage.user("压缩摘要").copy(isContextCheckpoint = true)
        val latest = UIMessage.user("当前输入")
        val effective = listOf(old, checkpoint, latest).limitContext(0)
        val messages = RpAssembler.assemble(RpConfig(true, fixture(), profile()), effective).messages
        assertFalse(messages.any { it.id == old.id })
        assertEquals(1, messages.count { it.id == checkpoint.id })
        assertEquals(1, messages.count { it.id == latest.id })
    }

    @Test
    fun snapshotsRoundTripAndOldConfigsDefaultToNonRp() {
        val config = ConversationConfig(rp = RpConfig(true, fixture(), profile()))
        assertEquals(config, Json.decodeFromString<ConversationConfig>(Json.encodeToString(config)))
        assertFalse(Json.decodeFromString<ConversationConfig>("{}").rp.enabled)
        val changed = config.copy(rp = config.rp.copy(profile = profile().copy(user = "另一个用户")))
        assertEquals("旅人", config.rp.profile.user)
        assertEquals("另一个用户", changed.rp.profile.user)
    }
}
