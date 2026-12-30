package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class TavernNativeLifecycleTest {
    private val initial = buildJsonObject { put("coins", 1) }
    private val rp = RpConfig(enabled = true, extensions = RpExtensions(interactiveHtml = true,
        mvu = RpMvuOptions(enabled = true, initialValues = initial)))
    private fun data(n: Int) = buildJsonObject { put("stat_data", buildJsonObject { put("coins", n) }); put("display_data", buildJsonObject { put("coins", n) }) }
    private val messages = listOf(TavernScriptMessage("floor", "assistant", "A path opens"))
    private fun scripts(vararg source: String) = rp.copy(extensions = rp.extensions.copy(tavernScripts = source.mapIndexed { i, text ->
        RpTavernScript(id = "script$i", name = "Script $i", content = text, enabled = true)
    }))

    @Test(timeout = 20000) fun actualPostUpdateEventsRunInPhaseOrderWithAsyncCallbacks() = runBlocking {
        val a = """
            await waitGlobalInitialized('Mvu');
            const mark=x=>updateVariablesWith(v=>{v.trace=(v.trace||'')+x;return v;},{type:'chat'});
            eventOn(Mvu.events.VARIABLE_UPDATE_ENDED, async (now,old)=>{await Promise.resolve();now.stat_data.coins=_.clamp(now.stat_data.coins,0,old.stat_data.coins+3);mark('a');});
            eventOn(Mvu.events.BEFORE_MESSAGE_UPDATE, ctx=>{ctx.variables.stat_data.coins++;mark('A');});
            eventOn(tavern_events.MESSAGE_RECEIVED,()=>{if(Mvu.getMvuData({type:'message'}).stat_data.coins!==7)throw Error('wrong phase');mark('r');});
        """.trimIndent()
        val b = """
            const mark=x=>updateVariablesWith(v=>{v.trace=(v.trace||'')+x;return v;},{type:'chat'});
            eventOn(Mvu.events.VARIABLE_UPDATE_ENDED, now=>{now.stat_data.coins++;mark('b');});
            eventOn(Mvu.events.BEFORE_MESSAGE_UPDATE, ctx=>{ctx.variables.stat_data.coins++;mark('B');});
            eventOn(tavern_events.MESSAGE_RECEIVED,()=>mark('R'));
        """.trimIndent()
        val result = TavernRuntime.dispatch(scripts(a,b), messages, TavernRuntime.MESSAGE_RECEIVED,
            args = JsonArray(listOf(JsonPrimitive(0))), mvuData = mapOf("floor" to data(10)),
            mvuPhase = TavernMvuPhase("floor", data(1)), nativeWritableId = "floor")
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals(JsonPrimitive(7), result.nativeMvuState?.get("coins"))
        assertEquals("abABrR", result.state.promptBindings()["trace"])
    }

    @Test(timeout = 20000) fun asyncFailureCannotPartiallyCommitThenNoInitOrCrossFloorNativeWrite() = runBlocking {
        val bad = """eventOn(Mvu.events.VARIABLE_UPDATE_ENDED, async v=>{
            insertOrAssignVariables({dirty:true},{type:'chat'});v.stat_data.coins=999;await Promise.resolve();throw Error('abort');});"""
        val failed = TavernRuntime.dispatch(scripts(bad), messages, TavernRuntime.MESSAGE_RECEIVED,
            mvuData = mapOf("floor" to data(2)), mvuPhase = TavernMvuPhase("floor", data(1)), nativeWritableId = "floor")
        assertTrue(failed.errors.isNotEmpty());assertNull(failed.nativeMvuState);assertNull(failed.state.promptBindings()["dirty"])
        val init = """await Mvu.replaceMvuData({stat_data:{coins:99}},{type:'message'});"""
        val rejected = TavernRuntime.dispatch(scripts(init), messages, TavernRuntime.INIT, mvuData = mapOf("floor" to data(1)))
        assertTrue(rejected.errors.isNotEmpty());assertNull(rejected.nativeMvuState)
        assertTrue(runCatching { TavernRuntime.dispatch(scripts("1"), messages, TavernRuntime.MESSAGE_RECEIVED,
            mvuData = mapOf("floor" to data(2)), nativeWritableId = "different") }.isFailure)
    }

    @Test fun continuationReplaysLaterBlocksAfterTrustedFloorState() {
        val first = """<JSONPatch>[{"op":"replace","path":"/coins","value":2}]</JSONPatch>"""
        val later = """<JSONPatch>[{"op":"delta","path":"/coins","value":3}]</JSONPatch>"""
        val msg = UIMessage.assistant("Opening").copy(rpMvuUpdates = listOf(first,later),
            rpMvuInteractiveState = buildJsonObject { put("coins",7) }, rpMvuInteractiveAfterBlocks = 1)
        val replay = RpMvu.replay(rp, listOf(msg))
        assertEquals(JsonPrimitive(10), replay.currentData["stat_data"]!!.jsonObject["coins"])
        assertEquals(JsonPrimitive(7), replay.dataBeforeModelUpdate(0)?.get("stat_data")?.jsonObject?.get("coins"))
        assertTrue(replay.appliedModelUpdate(0))
        assertNotEquals(msg.tavernMvuRevision(), msg.copy(rpMvuUpdates = listOf(first)).tavernMvuRevision())
        assertEquals(msg.tavernMvuRevision(), msg.copy(rpMvuInteractiveState = initial).tavernMvuRevision())
    }

    @Test fun dynamicFragmentNeverPromotesUntrustedMarkupToExecutableCode() {
        val parsed = TavernDynamicMarkup().parse("""<button onclick="throw Error(1)" data-choice="east">East</button><script>throw Error(2)</script><iframe src="https://example.com"></iframe>""")
        assertTrue(parsed.contains("data-choice"));assertTrue(parsed.contains("East"));assertFalse(parsed.contains("onclick"));assertFalse(parsed.contains("throw Error"));assertFalse(parsed.contains("example.com"))
    }

    @Test(timeout = 20000) fun dynamicDomAndNativeRenderEventUseActualSelectedHistory() = runBlocking {
        val history = listOf(UIMessage.user("I choose"),UIMessage.assistant("Next"))
        val html = """<div id="area"></div><script type="module">
            await waitGlobalInitialized('Mvu');
            eventOn(tavern_events.CHARACTER_MESSAGE_RENDERED,()=>{
              const rows=getChatMessages('0-{{lastMessageId}}');
              document.getElementById('area').innerHTML='<p>'+rows[0].message+'</p><button class="next">Continue</button>';
              jQuery(document).on('click','button.next',()=>triggerSlash('/send Continue | /trigger'));
            });</script>"""
        val input = JsonObject(TavernPageReader.input(TavernPage("demo",html),rp,history,false) + ("interactive" to JsonPrimitive(true)))
        var step = 0
        runTavernPage(input) { frame -> when(step++) {
            0 -> { assertTrue(frame.choices.isEmpty());TAVERN_FRAME_RENDERED }
            1 -> { assertEquals(listOf("Continue"),frame.choices);assertTrue(RpStaticBeauty.decode(frame.encoded!!).contains("I choose"));0 }
            else -> { assertEquals(StAction.Send("Continue"),frame.send);null }
        } }
        assertEquals(3,step)
    }

    @Test(timeout = 15000) fun renderedEventCannotAuthorizeSendingOrMutation() = runBlocking {
        val html = """<p>Test</p><script>eventOn(tavern_events.CHARACTER_MESSAGE_RENDERED,()=>triggerSlash('/send Surprise | /trigger'));</script>"""
        val input = JsonObject(TavernPageReader.input(TavernPage("unsafe",html),rp,listOf(UIMessage.assistant("Test")),false) + ("interactive" to JsonPrimitive(true)))
        assertTrue(runCatching { runTavernPage(input) { TAVERN_FRAME_RENDERED } }.isFailure)
    }
}
