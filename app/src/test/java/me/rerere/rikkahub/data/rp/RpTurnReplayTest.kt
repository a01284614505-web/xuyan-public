package me.rerere.rikkahub.data.rp

import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class RpTurnReplayTest {
    private val story = RpConfig(
        enabled = true,
        profile = RpProfile(character = "阿林", personality = "慢热"),
        world = RpWorld("测试", listOf(WorldRow("地点", "病房密码", listOf("医院"), false, true, true))),
        extensions = RpExtensions(
            mvu = RpMvuOptions(enabled = true, initialValues = JsonObject(mapOf("hp" to JsonPrimitive(7)))),
            choicesEnabled = true,
        ),
    )

    @Test fun normalDiscussionThenResume() = runBlocking {
        val store = mutableListOf(UIMessage.user("出门"), UIMessage.assistant("小巷"))
        val prior = RpMvu.replay(story, store).currentData
        val window = RpDiscussion()
        val question = "先别写医院，讨论一下人物设定"
        val sent = mutableListOf<List<UIMessage>>()
        suspend fun fake(request: RpDiscussion.Request): String {
            sent.add(discussionMessages(story, request))
            return "怕冷<UpdateVariable>_.set('hp', 0);</UpdateVariable>"
        }
        window.ask(question, ::fake)
        window.ask("再说说", ::fake)
        val first = sent.first()
        assertEquals(listOf(MessageRole.SYSTEM, MessageRole.USER, MessageRole.USER), first.map { it.role })
        assertTrue(first[1].toText().contains("慢热"))
        assertEquals(question, first.last().toText())
        assertEquals(question, sent.last()[2].toText())
        assertEquals(MessageRole.ASSISTANT, sent.last()[3].role)
        for (message in sent.flatten()) {
            assertFalse(message.toText().contains("病房密码"))
            assertFalse(message.toText().contains("小巷"))
            assertFalse(message.toText().contains("<choices>"))
            assertFalse(message.toText().contains("stat_data"))
        }
        window.close()
        store += UIMessage.user("进茶馆")
        val resumed = assembleRpRequest(story, store).messages
        assertEquals(prior, RpMvu.replay(story, store).currentData)
        assertEquals(listOf("出门", "小巷", "进茶馆"), store.map { it.toText() })
        assertFalse(resumed.any { "医院" in it.toText() || "怕冷" in it.toText() || "病房密码" in it.toText() })
        val otherBranch = store.dropLast(1) + UIMessage.user("进医院")
        assertTrue(assembleRpRequest(story, otherBranch).messages.any { "病房密码" in it.toText() })
    }

    @Test fun disabledStoryRejectsDiscussion() = runBlocking {
        val result = runCatching {
            discussionMessages(story.copy(enabled = false), RpDiscussion.Request(emptyList(), "测试"))
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun macroSeedReplaysPerCandidateWithoutChangingLegacyOrWorld() = runBlocking {
        val preset = basicRpPreset()
        val config = story.copy(preset = preset.copy(entries = preset.entries.map {
            if (it.identifier == "identity") it.copy(content = "骰子{{roll::1d10000}}") else it
        }))
        val prefix = listOf(UIMessage.user("医院"))
        suspend fun request(seed: Int?) = assembleRpRequest(config.copy(macroSeed = seed), prefix).messages.map { it.toText() }
        val legacy = request(null)
        assertTrue("骰子" + Random(prefix.last().id.toString().hashCode()).nextInt(1, 10001) in legacy)
        val preview = request(712)
        val candidate = UIMessage.assistant("新候选").copy(rpMacroSeed = 712)
        assertTrue("骰子" + Random(712).nextInt(1, 10001) in preview)
        assertEquals(preview, request(candidate.rpMacroSeed))
        assertEquals(legacy, request(UIMessage.assistant("旧候选").rpMacroSeed))
        assertEquals(legacy.filterNot { it.startsWith("骰子") }, preview.filterNot { it.startsWith("骰子") })
    }
}
