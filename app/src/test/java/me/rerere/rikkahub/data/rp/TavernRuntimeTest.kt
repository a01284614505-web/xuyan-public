package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TavernRuntimeTest {
    private fun config(source: String, state: TavernRuntimeState = TavernRuntimeState(), enabled: Boolean = true): RpConfig =
        RpConfig(enabled = true, extensions = RpExtensions(
            tavernScripts = listOf(RpTavernScript(
                id = "script-1", name = "测试脚本", content = source, enabled = enabled,
            )),
            tavernRuntimeState = state,
        ))
    private val messages = listOf(
        TavernScriptMessage("msg-user", "user", "你好"),
        TavernScriptMessage("msg-ai", "assistant", "长楼层"),
    )

    @Test fun disabledScriptsNeverInvokeEvaluator() = runBlocking {
        val conf = config("throw new Error('not run')", enabled = false)
        val result = TavernRuntime.dispatch(conf, messages, TavernRuntime.MESSAGE_RECEIVED,
            evaluator = { _, _ -> error("disabled script executed") })
        assertEquals(TavernRuntimeState(), result.state)
        assertTrue(result.errors.isEmpty())
        val off = TavernRuntime.dispatch(conf.copy(enabled = false), messages, TavernRuntime.INIT,
            evaluator = { _, _ -> error("non-RP script executed") })
        assertTrue(off.errors.isEmpty())
    }

    @Test fun fakeEvaluatorCannotCommitForeignScopesOrMalformedVariables() = runBlocking {
        val conf = config("1")
        fun envelope(variables: String) = buildJsonObject {
            put("result", """{"variables":$variables,"once":[],"buttons":[]}""")
        }.toString()
        val foreign = TavernRuntime.dispatch(conf, messages, TavernRuntime.MESSAGE_RECEIVED,
            evaluator = { _, _ -> envelope("""{"script:other":{"secret":1}}""") })
        assertTrue(foreign.errors.isNotEmpty())
        assertEquals(conf.extensions.tavernRuntimeState, foreign.state)
        val pollution = TavernRuntime.dispatch(conf, messages, TavernRuntime.MESSAGE_RECEIVED,
            evaluator = { _, _ -> envelope("""{"chat":{"__proto__":{"polluted":true}}}""") })
        assertTrue(pollution.errors.isNotEmpty())
        assertEquals(conf.extensions.tavernRuntimeState, pollution.state)
    }

    @Test(timeout = 20_000) fun actualJavascriptReadsCurrentMessageAndPersistsScopedEvents() = runBlocking {
        val source = """
            insertVariables({count:0}, {type:'chat'});
            eventOn(tavern_events.MESSAGE_RECEIVED, id => {
                const msg = getChatMessages(id)[0];
                updateVariablesWith(v => { v.count++; v.last = msg.message; return v; }, {type:'chat'});
                replaceVariables({seen:true}, {type:'message',message_id:id});
                insertOrAssignVariables({nested:{a:1}}, {type:'script'});
            });
            eventOnce(tavern_events.MESSAGE_RECEIVED, () => insertOrAssignVariables({once:1}, {type:'chat'}));
            appendInexistentScriptButtons([{name:'继续',visible:true}]);
            eventOn(getButtonEvent('继续'),()=>insertOrAssignVariables({pressed:true},{type:'chat'}));
        """.trimIndent()
        val args = JsonArray(listOf(JsonPrimitive(1)))
        val first = TavernRuntime.dispatch(config(source), messages, TavernRuntime.MESSAGE_RECEIVED,args)
        assertTrue(first.errors.toString(), first.errors.isEmpty())
        assertEquals("1", first.state.promptBindings()["count"])
        assertEquals("长楼层", first.state.promptBindings()["last"])
        assertEquals(JsonPrimitive(true), first.state.variables["message:msg-ai"]?.get("seen"))
        assertEquals(JsonPrimitive(1), first.state.variables["script:script-1"]?.get("nested")?.jsonObject?.get("a"))
        assertEquals(listOf("继续"),first.buttons["script-1"])
        val second = TavernRuntime.dispatch(config(source,first.state),messages,TavernRuntime.MESSAGE_RECEIVED,args)
        assertTrue(second.errors.toString(),second.errors.isEmpty())
        assertEquals("2",second.state.promptBindings()["count"])
        assertEquals(first.state.once,second.state.once)
        val button=TavernRuntime.dispatch(config(source,second.state),messages,TavernRuntime.buttonEvent("继续"),
            targetScriptId="script-1")
        assertTrue(button.errors.toString(),button.errors.isEmpty())
        assertEquals("true",button.state.promptBindings()["pressed"])
    }

    @Test(timeout = 20_000) fun scriptFailureIsAtomicAndNoHostAccess() = runBlocking {
        for (body in listOf(
            "insertOrAssignVariables({bad:1});fetch('https://example.com')",
            "insertOrAssignVariables({bad:1});require('fs')",
            "insertOrAssignVariables({bad:1});document.body",
            "insertOrAssignVariables({bad:1});getVariables({type:'script',script_id:'someone-else'})",
        )) {
            val conf=config(body)
            val result=TavernRuntime.dispatch(conf,messages,TavernRuntime.INIT)
            assertTrue(body,result.errors.isNotEmpty())
            assertEquals(conf.extensions.tavernRuntimeState,result.state)
        }
    }

    @Test(timeout = 20_000) fun nativeMvuSnapshotIsReadableButCannotBeOverwritten() = runBlocking {
        val data = mapOf("msg-ai" to buildJsonObject { put("stat_data", buildJsonObject { put("hp",5) }) })
        val source = "insertOrAssignVariables({hp:Mvu.getMvuData({type:'message',message_id:-1}).stat_data.hp},{type:'chat'})"
        val ok=TavernRuntime.dispatch(config(source),messages,TavernRuntime.INIT,mvuData=data)
        assertTrue(ok.errors.toString(),ok.errors.isEmpty())
        assertEquals("5",ok.state.promptBindings()["hp"])
        val bad=TavernRuntime.dispatch(config("replaceVariables({stat_data:{hp:100}},{type:'message',message_id:-1})"),
            messages,TavernRuntime.INIT,mvuData=data)
        assertTrue(bad.errors.isNotEmpty())
        assertTrue(bad.state.variables.isEmpty())
    }

    @Test fun retainScriptsDoesNotExposePrivateValuesInPrompt() {
        val state=TavernRuntimeState(variables=mapOf("chat" to buildJsonObject { put("a",1) },
            "script:x" to buildJsonObject { put("hidden",true) }), initialized=setOf("x","y"))
        assertEquals(mapOf("a" to "1"),state.promptBindings())
        assertEquals(setOf("y"),state.retainScripts(setOf("y")).initialized)
        assertFalse(state.retainScripts(setOf("y")).variables.containsKey("script:x"))
    }

    @Test(timeout = 20_000)
    fun importedButtonBoundaryWorksAndDynamicOverflowRollsBack() = runBlocking {
        val limit = RpTavernImporter.MAX_BUTTONS
        val length = RpTavernImporter.MAX_BUTTON_NAME_LENGTH
        val names = List(limit - 1) { "button-$it" } + "x".repeat(length)
        val base = config("eventOn(getButtonEvent(${JsonPrimitive(names.last())}), () => insertOrAssignVariables({pressed:true}));")
        val script = base.extensions.tavernScripts.single().copy(buttons = names.map { RpTavernButton(it) })
        val withButtons = base.copy(extensions = base.extensions.copy(tavernScripts = listOf(script)))
        val init = TavernRuntime.dispatch(withButtons, messages, TavernRuntime.INIT)
        assertTrue(init.errors.toString(), init.errors.isEmpty())
        assertEquals(names, init.buttons[script.id])
        val ready = withButtons.copy(extensions = withButtons.extensions.copy(tavernRuntimeState = init.state))
        val clicked = TavernRuntime.dispatch(ready, messages, TavernRuntime.buttonEvent(names.last()), targetScriptId = script.id)
        assertTrue(clicked.errors.toString(), clicked.errors.isEmpty())
        assertEquals("true", clicked.state.promptBindings()["pressed"])
        for (dynamicNames in listOf(
            List(limit + 1) { "item-$it" },
            listOf("x".repeat(length + 1)),
            listOf("duplicate", "duplicate"),
            listOf("control\u0001"),
        )) {
            val buttons = JsonArray(dynamicNames.map { name -> buildJsonObject { put("name", name); put("visible", true) } })
            val invalid = config("insertOrAssignVariables({changed:true});replaceScriptButtons($buttons);")
            val result = TavernRuntime.dispatch(invalid, messages, TavernRuntime.INIT)
            assertTrue(result.errors.isNotEmpty())
            assertEquals(TavernRuntimeState(), result.state)
        }
    }

    private fun scriptWithExactBytes(size: Int, multibyte: Boolean = false): String {
        val body = "insertOrAssignVariables({large:'ok'},{type:'chat'});"
        val pad = size - body.length - 4
        val content = body + "/*" + (if (multibyte) "汉".repeat(pad / 3) + "a".repeat(pad % 3) else "a".repeat(pad)) + "*/"
        assertEquals(size, content.encodeToByteArray().size)
        return content
    }

    @Test(timeout = 60_000) fun largeSyntheticScriptsReachRuntimeWithinSharedBudgetAndConsent() = runBlocking {
        for (size in listOf(65_535, 65_536, 65_537, 142_948, 105_169, 94_785, 262_144)) {
            val source = scriptWithExactBytes(size, multibyte = size > 100_000)
            val active = config(source)
            var calls = 0
            val result = TavernRuntime.dispatch(active, messages, TavernRuntime.INIT, evaluator = { code, remaining ->
                calls++
                assertTrue(code.contains("insertOrAssignVariables"))
                assertTrue(remaining in 1L..5000L)
                """{"result":"{\"variables\":{},\"once\":[],\"buttons\":[]}"}"""
            })
            assertEquals("size=$size", 1, calls)
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            val inactive = TavernRuntime.dispatch(config(source, enabled = false), messages, TavernRuntime.INIT,
                evaluator = { _, _ -> error("unconsented source executed") })
            assertTrue(inactive.state.initialized.isEmpty())
        }
        val over = config(scriptWithExactBytes(262_145, true))
        val invalid = TavernRuntime.dispatch(over, messages, TavernRuntime.INIT,
            evaluator = { _, _ -> error("over-budget source executed") })
        assertTrue(invalid.errors["registry"].orEmpty().contains("262145"))
        assertEquals(over.extensions.tavernRuntimeState, invalid.state)
    }

    @Test(timeout = 60_000) fun largeApprovedSyntheticSourceActuallyExecutesInQuickJs() = runBlocking {
        // No user-provided executable code: a single bounded variable write + inert padding.
        for (size in listOf(142_948, 262_144)) {
            val result = TavernRuntime.dispatch(config(scriptWithExactBytes(size, multibyte = true)), messages, TavernRuntime.INIT)
            assertTrue("size=$size: ${result.errors}", result.errors.isEmpty())
            assertEquals("ok", result.state.promptBindings()["large"])
        }
        val source = scriptWithExactBytes(142_948) + "updatePreset({});"
        val unexpected = TavernRuntime.dispatch(config(source), messages, TavernRuntime.INIT)
        assertTrue(unexpected.errors.isNotEmpty())
        assertTrue("failed script must not commit any writes", unexpected.state.variables.isEmpty())
    }


}
