package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.rp.tavern.TavernExtensionImporter
import org.junit.Assert.*
import org.junit.Test

class TavernCompatibilityTest {
    private val source = """
        $(() => {
            const ctx = SillyTavern.getContext();
            const removed = () => { throw Error('removed'); };
            eventOn(event_types.CHARACTER_MESSAGE_RENDERED, removed);
            eventClearListener(removed);
            appendInexistentScriptButtons([{name:'Next',visible:true}]);
            ctx.eventSource.on(ctx.eventTypes.CHARACTER_MESSAGE_RENDERED, (id, kind) => {
                triggerSlash('/setvar key=score 4');
                triggerSlash('/incvar score');
                ctx.variables.global.set('scene','garden');
                replaceVariables({hp:3},{type:'message',message_id:-2});
                replaceVariables({hp:2},{type:'message',message_id:id});
                const [line] = getChatMessages('-2--1',{role:'assistant'});
                insertOrAssignVariables({kind,who:line.name,hp:getAllVariables().hp,
                    summary:substitudeMacros('{{getglobalvar::scene}} {{getvar::score}} {{lastMessage}}')});
            });
            eventOnButton(getButtonEvent('Next'), () => triggerSlash('/qr 0'));
        });
    """.trimIndent()

    private fun config(body: String) = RpConfig(
        enabled = true, profile = RpProfile(character = "Amy", user = "Sam"),
        extensions = RpExtensions(
            tavernScripts = listOf(RpTavernScript(id = "story", name = "Story", content = body, enabled = true)),
            repliesEnabled = true, replies = listOf(RpReply("Next", "Hello {{char}}")),
        ),
    )

    @Test fun inspectionSeparatesReadyCallbacksFromBrowserDependencies() {
        fun inspect(body: String) = TavernExtensionImporter.inspect(body.byteInputStream(), "story.js")
        val report = inspect(source)
        assertTrue(report.report, report.supported)
        assertTrue(report.report.contains("/qr"))
        val imported = RpTavernImporter.parse(buildJsonObject {
            put("name", "story")
            put("content", source)
            put("enabled", true)
        })
        assertFalse(imported.scripts.single().enabled)
        assertTrue(imported.warnings.any { "/qr" in it })
        for (bad in listOf("$('#chat')", "triggerSlash('/send hello')",
            "eventOn(tavern_events.GENERATION_STARTED,()=>{})", "getChatMessages(-1,{include_swipes:true})")) {
            assertFalse(bad, inspect(bad).supported)
        }
    }

    @Test(timeout = 20_000) fun renderedStateAndExplicitDraftStayOnSelectedBranch() = runBlocking {
        val rp = config(source)
        val user = UIMessage.user("Hello")
        val selected = listOf(user, UIMessage.assistant("Hi {{user}}"))
        val history = rp.tavernHistory(selected)
        val rendered = TavernRuntime.dispatch(rp, history.messages, TavernRuntime.CHARACTER_RENDERED,
            JsonArray(listOf(JsonPrimitive(1), JsonPrimitive("normal"))))
        assertTrue(rendered.errors.toString(), rendered.errors.isEmpty())
        assertEquals("garden 5 Hi {{user}}", rendered.state.promptBindings()["summary"])
        assertEquals("Amy", rendered.state.promptBindings()["who"])
        assertEquals("2", rendered.state.promptBindings()["hp"])
        assertNull(rendered.replyDraft)
        val saved = rp.withTavernCheckpoint(history, 2, rendered.state)
        val other = listOf(user, UIMessage.assistant("Other"))
        assertEquals(TavernRuntimeState(), saved.tavernState(other))
        assertTrue(saved.tavernButtons(other).isEmpty())
        assertEquals("Next", saved.tavernButtons(selected).single().label)
        val clicked = TavernRuntime.dispatch(saved, history.messages, TavernRuntime.buttonEvent("Next"),
            targetScriptId = "story")
        assertTrue(clicked.errors.toString(), clicked.errors.isEmpty())
        assertEquals("Hello Amy", clicked.replyDraft)
    }

    @Test(timeout = 20_000) fun commandFailuresRollBackAndNoAutomaticDraftIsAccepted() = runBlocking {
        for (bad in listOf("triggerSlash('/qr 0')", "triggerSlash('/send x')",
            "triggerSlash('/incvar score | /send x')", "replaceVariables({n:Infinity})",
            "getVariables({type:'extension',extension_id:'other'})", "getChatMessages(0,{include_swipes:true})")) {
            val result = TavernRuntime.dispatch(config("insertVariables({dirty:true});$bad"), emptyList(), TavernRuntime.INIT)
            assertTrue(bad, result.errors.isNotEmpty())
            assertEquals(TavernRuntimeState(), result.state)
            assertNull(result.replyDraft)
        }
        val forged = TavernRuntime.dispatch(config("1"), emptyList(), TavernRuntime.INIT, evaluator = { _, _ ->
            buildJsonObject { put("result", """{"variables":{"chat":{"dirty":true}},"replyIndex":0}""") }.toString()
        })
        assertTrue(forged.errors.isNotEmpty())
        assertEquals(TavernRuntimeState(), forged.state)
        assertNull(forged.replyDraft)
    }
}
