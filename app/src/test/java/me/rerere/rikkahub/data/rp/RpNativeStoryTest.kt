package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.service.ConversationInbox
import me.rerere.rikkahub.service.InboxTurn
import me.rerere.rikkahub.ui.pages.chat.renderStory
import org.junit.Assert.*
import org.junit.Test

class RpNativeStoryTest {
    private val rules = RpMvu.constraints("""{
        "/HP":{"type":"integer","min":0,"max":10},
        "/name":{"type":"string","maxLength":8},
        "/ready":{"type":"boolean"}
    }""")
    private val initial = RpMvu.initialValues("""{"HP":5,"name":"A","ready":true}""")
    private val config = RpConfig(enabled = true, extensions = RpExtensions(
        choicesEnabled = true, statusEnabled = true, mvu = RpMvuOptions(true, initial, rules)
    ))
    private val raw = """Door<status>Light: 50%</status><choices>["Go  east!","Wait"]</choices>"""
    private fun patch(ops: String) = RpMvu.complete(config, UIMessage.assistant("Turn<JSONPatch>[$ops]</JSONPatch>"))

    @Test fun displayAndReloadDoNotSendOrRewriteHistory() = runBlocking {
        val message = UIMessage.assistant(raw)
        val restored = Json.decodeFromString<UIMessage>(Json.encodeToString(message))
        val inbox = ConversationInbox()
        val output = checkNotNull(renderStory(config, restored, 0))
        assertEquals("Door", (output.parts.single() as UIMessagePart.Text).text)
        assertEquals(listOf("Light: 50%"), output.status)
        val options = checkNotNull(output.choices)
        assertTrue(options.native)
        assertEquals(listOf("Go  east!", "Wait"), options.options)
        assertEquals(raw, restored.toText())
        assertTrue(RpAssembler.assemble(config, listOf(restored)).messages.any { it.toText() == raw })
        val tap = StoryTap(options.options)
        val branch = listOf(restored.id)
        fun send(line: String): Boolean {
            if (!RpNativeStory.accepts(config, listOf(restored), branch, line)) return false
            inbox.enqueue(listOf(UIMessagePart.Text(line)), storySource = restored.id, nativeBranch = branch)
            return true
        }
        assertNull(inbox.takeNext())
        assertFalse(tap.select("other", ::send))
        assertFalse(tap.select("Wait") { false })
        assertTrue(tap.select("Go  east!", ::send))
        assertFalse(tap.select("Wait", ::send))
        val turn = (inbox.takeNext() as InboxTurn.Message).message
        assertEquals(branch, turn.nativeBranch)
        assertTrue(turn.answer)
        assertFalse(turn.asCharacter)
        assertEquals("Go  east!", (turn.parts.single() as UIMessagePart.Text).text)
        assertNull(inbox.takeNext())
    }

    @Test fun disabledUserAndStaleSelectionsHaveNoAction() = runBlocking {
        val user = UIMessage.user(raw)
        val reply = UIMessage.assistant(raw)
        val history = listOf(user, reply)
        val branch = history.map { it.id }
        val off = config.copy(extensions = config.extensions.copy(choicesEnabled = false))
        assertNull(renderStory(config, user, 0)?.choices)
        assertNull(renderStory(off, reply, 0)?.choices)
        assertFalse(RpNativeStory.accepts(off, history, branch, "Wait"))
        assertFalse(RpNativeStory.accepts(config.copy(enabled = false), history, branch, "Wait"))
        assertFalse(RpNativeStory.accepts(config, listOf(user), listOf(user.id), "Wait"))
        assertFalse(RpNativeStory.accepts(config, history + UIMessage.user("free text"), branch, "Wait"))
        assertFalse(RpNativeStory.accepts(config, listOf(UIMessage.user("IF"), reply), branch, "Wait"))
        assertFalse(RpNativeStory.accepts(config, listOf(user, UIMessage.assistant(raw)), branch, "Wait"))
        assertFalse(RpNativeStory.accepts(config, history, branch, "Go east!"))
        assertTrue(RpNativeStory.accepts(config, history, branch, "Wait"))
    }

    @Test fun boundedStaticSyntaxRejectsCommandsAndAmbiguity() {
        assertEquals(listOf("东", "西"), RpNativeStory.choices("<options>\n1. 东\n2. 西\n</options>")?.options)
        listOf("", "Go", "/send bad", "go|/trigger", "<script>", "{{user}}", "javascript:alert(1)",
            "a\nb", "\u202Eevil", "x".repeat(257)).forEach {
            val body = JsonArray(listOf(JsonPrimitive("Go"), JsonPrimitive(it)))
            assertNull(RpNativeStory.choices("<choices>$body</choices>"))
        }
        assertNull(RpNativeStory.choices("~~~\n$raw"))
        assertNull(RpNativeStory.choices(raw + raw))
        assertNull(RpNativeStory.choices("<options>Only one</options>"))
        assertNull(RpNativeStory.choices("""<choices>["A",1]</choices>"""))
    }

    @Test fun replayRollsBackRejectedFloorsRetriesAndForks() {
        val first = patch("""{"op":"test","path":"/HP","value":5},{"op":"delta","path":"/HP","value":2}""")
        val retry = patch("""{"op":"replace","path":"/HP","value":3}""")
        val prefix = listOf(UIMessage.user("start"))
        fun hp(messages: List<UIMessage>) = RpMvu.variable(RpMvu.replay(config, messages).currentData, "stat_data.HP")
        assertEquals("7", hp(prefix + first + first))
        assertEquals("3", hp(prefix + retry))
        assertEquals("5", hp(prefix))
        listOf(
            """{"op":"test","path":"/HP","value":7}""",
            """{"op":"replace","path":"/HP","value":11}""",
            """{"op":"replace","path":"/HP","value":1.5}""",
            """{"op":"replace","path":"/ready","value":"false"}""",
            """{"op":"replace","path":"/name","value":"123456789"}""",
            """{"op":"remove","path":"/ready"}""",
        ).forEach {
            val bad = patch("""{"op":"delta","path":"/HP","value":1},$it""")
            val replay = RpMvu.replay(config, prefix + first + bad)
            assertTrue(replay.warnings.isNotEmpty())
            assertEquals("7", RpMvu.variable(replay.dataAtFloor(-1)!!, "stat_data.HP"))
        }
        assertTrue(runCatching { RpMvu.constraints("""{"/HP":{"type":"number","eval":"run()"}}""") }.isFailure)
    }

    @Test fun nativeMetersUseSelectedFloorAndStaticFields() {
        val step = patch("""{"op":"delta","path":"/HP","value":2}""")
        val replay = RpMvu.replay(config, listOf(UIMessage.user("go"), step))
        fun meter(i: Int) = StoryFields.variables(replay.dataAtFloor(i)!!.getValue("stat_data").jsonObject, rules)
            .first { it.label == "HP" }.progress
        assertEquals(0.5f, meter(0))
        assertEquals(0.7f, meter(1))
        assertEquals(0.25f, StoryFields.static("""{"Fuel":{"value":1,"max":4}}""").single().progress)
        assertEquals(0.4f, StoryFields.static("Power: 40%").single().progress)
        assertTrue(StoryFields.static("""{"X":"<script>","_hidden":1}""").isEmpty())
    }
}
