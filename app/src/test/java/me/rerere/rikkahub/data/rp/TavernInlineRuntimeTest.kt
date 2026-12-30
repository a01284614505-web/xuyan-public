package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class TavernInlineRuntimeTest {
    private val rp = RpConfig(enabled = true, extensions = RpExtensions(interactiveHtml = true,
        mvu = RpMvuOptions(enabled = true, initialValues = buildJsonObject { put("coins", 1) })))
    private val floor = UIMessage.assistant("A route opens")
    private val sibling = UIMessage.assistant("A different route")
    private val story = Conversation.ofId(Uuid.random(), messages = listOf(MessageNode(messages = listOf(floor, sibling))))
        .copy(config = ConversationConfig(rp = rp))
    private fun obj(vararg values: Pair<String, JsonElement>) = JsonObject(mapOf(*values))
    private fun input(source: String, interactive: Boolean = true): JsonObject {
        val page = TavernPage("demo", source)
        return JsonObject(TavernPageReader.input(page, rp, story.currentMessages, false) + ("interactive" to JsonPrimitive(interactive)))
    }

    @Test(timeout = 20000) fun realInlineClickProducesActionAndScopedMutation() = runBlocking {
        val html = """<div class="options"><button data-choice="east">East</button></div><script>
            jQuery(document).on('click','.options button[data-choice=east]',async function(){
                await waitGlobalInitialized('Mvu');
                const m=Mvu.getMvuData({type:'message',message_id:'latest'});
                m.stat_data.coins+=2;await Mvu.replaceMvuData(m,{type:'message',message_id:'latest'});
                insertOrAssignVariables({route:'east'}, {type:'chat'});
                triggerSlash('/send East | /trigger');
            });</script>""".trimIndent()
        var step = 0
        runTavernPage(input(html)) { frame ->
            if (step++ == 0) { assertNull(frame.mutation); assertNull(frame.send); assertEquals(listOf("East"), frame.choices); 0 }
            else {
                assertEquals(StAction.Send("East"), frame.send)
                val mutation = requireNotNull(frame.mutation)
                assertEquals(JsonPrimitive(3), mutation.statData?.get("coins"))
                assertEquals(JsonPrimitive("east"), mutation.chat?.get("route"))
                val saved = story.applyTavernPageMutation(floor.id, mutation)
                assertEquals(JsonPrimitive(3), RpMvu.replay(saved.config!!.rp, saved.currentMessages).currentData["stat_data"]!!.jsonObject["coins"])
                assertEquals(JsonPrimitive("east"), saved.config!!.rp.tavernState(saved.currentMessages).variables["chat"]?.get("route"))
                null
            }
        }
        assertEquals(2, step)
    }

    @Test fun statePersistsAcrossRoundsAndSerializationButRollsBackOnSelect() {
        val saved = story.applyTavernPageMutation(floor.id, TavernPageMutation(chat = obj("route" to JsonPrimitive("east")),
            statData = obj("coins" to JsonPrimitive(7))))
        val restored = Json.decodeFromString(Conversation.serializer(), Json.encodeToString(Conversation.serializer(), saved))
        val next = restored.currentMessages + UIMessage.user("Continue") + UIMessage.assistant("The next floor")
        assertEquals(JsonPrimitive(7), RpMvu.replay(restored.config!!.rp, next).currentData["stat_data"]!!.jsonObject["coins"])
        assertEquals("east", restored.config!!.rp.tavernForPrompt(next).extensions.bindings["route"])
        val selectedOther = restored.copy(messageNodes = restored.messageNodes.map { it.copy(selectIndex = 1) })
        assertEquals(JsonPrimitive(1), RpMvu.replay(selectedOther.config!!.rp, selectedOther.currentMessages).currentData["stat_data"]!!.jsonObject["coins"])
        assertNull(selectedOther.config!!.rp.tavernState(selectedOther.currentMessages).variables["chat"]?.get("route"))
        assertFalse(selectedOther.matchesTavernPage(restored, floor.id))
        assertTrue(restored.matchesTavernPage(restored, floor.id))
    }

    @Test fun invalidStateIsAtomicAndUnrelatedConversationCannotReuseGrant() {
        val guarded = story.copy(config = ConversationConfig(rp = rp.copy(extensions = rp.extensions.copy(mvu =
            rp.extensions.mvu.copy(constraints = obj("/coins" to obj("type" to JsonPrimitive("integer"), "min" to JsonPrimitive(0))))))))
        assertTrue(runCatching { guarded.applyTavernPageMutation(floor.id, TavernPageMutation(chat = obj("route" to JsonPrimitive("bad")), statData = obj("coins" to JsonPrimitive(-5)))) }.isFailure)
        assertNull(guarded.currentMessages.single().rpMvuInteractiveState)
        assertFalse(guarded.copy(id = Uuid.random()).matchesTavernPage(guarded, floor.id))
        assertTrue(runCatching { story.applyTavernPageMutation(floor.id, TavernPageMutation(message = obj("stat_data" to obj("coins" to JsonPrimitive(5))))) }.isFailure)
    }

    @Test(timeout = 10000) fun loadTimeSendAndUnapprovedWritesCannotEscape() = runBlocking {
        assertTrue(runCatching { runTavernPage(input("<script>triggerSlash('/send surprise | /trigger')</script>")) { null } }.isFailure)
        val click = """<button onclick="replaceVariables({x:1},{type:'chat'})">Click</button>"""
        assertTrue(runCatching { runTavernPage(input(click, false)) { 0 } }.isFailure)
        val scoped = """<button onclick="replaceVariables({x:1},{type:'global'})">Click</button>"""
        assertTrue(runCatching { runTavernPage(input(scoped)) { 0 } }.isFailure)
    }

    @Test fun trustedSourceDigestIsIndependentOfInertTextButNotCode() {
        val a = TavernPage("a", """<div>left</div><button onclick="triggerSlash('/setinput x')">X</button>""")
        val b = a.copy(html = a.html.replace("left", "right"))
        val c = a.copy(html = a.html.replace("setinput x", "setinput y"))
        // Raw HTML is approved byte-for-byte, including all event attributes and script types.
        assertNotEquals(a.sourceKey(), b.sourceKey())
        assertNotEquals(a.sourceKey(), c.sourceKey())
        // Only output from a reviewed inert-text substitution shares the template binding.
        val template = a.html.replace("left", "$" + "1")
        val reviewedA = a.copy(reviewedSource = template)
        val reviewedB = b.copy(reviewedSource = template)
        val reviewedC = c.copy(reviewedSource = template.replace("setinput x", "setinput y"))
        assertEquals(reviewedA.sourceKey(), reviewedB.sourceKey())
        assertNotEquals(reviewedA.sourceKey(), reviewedC.sourceKey())
    }
}
