package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class TavernAdvancedMvuTest {
    private val rp = RpConfig(enabled = true, extensions = RpExtensions(mvu = RpMvuOptions(enabled = true,
        initialValues = buildJsonObject { put("coins", 1); put("trail", JsonArray(emptyList())) })))
    private val model = """<UpdateVariable>_.set('coins',99); _.add('missing',4);</UpdateVariable>"""
    private val schema = """
        import { registerMvuSchema } from 'https://testingcf.jsdelivr.net/gh/StageDog/tavern_resource/dist/util/mvu_zod.js';
        export const Schema = z.object({coins:z.coerce.number().transform(v=>_.clamp(v,0,10)),trail:z.array(z.string()).default([]).transform(v=>_(v).takeRight(20).value())});
        $(() => { registerMvuSchema(Schema); });
    """.trimIndent()
    private fun cfg(vararg sources: String) = rp.copy(extensions = rp.extensions.copy(tavernScripts = sources.mapIndexed { i, source ->
        RpTavernScript(id = "s$i", name = "script$i", content = source, enabled = true)
    }))
    private fun native(msg: UIMessage, config: RpConfig) = RpMvu.replay(config, listOf(msg)).currentData
    private fun phase(msg: UIMessage, config: RpConfig): TavernMvuPhase {
        val plan = requireNotNull(RpMvu.advancedPlan(config, listOf(msg)))
        return TavernMvuPhase(msg.id.toString(), plan.before, 0, plan)
    }

    @Test(timeout = 30000) fun actualZodAndCommandLifecycleRewritesBeforeApplyingAndSkipsFailedCommand() = runBlocking {
        val handlers = """
            eventOn(Mvu.events.VARIABLE_UPDATE_STARTED, v=>{v.stat_data.coins=2;});
            eventOn(Mvu.events.COMMAND_PARSED, (v,commands,text)=>{if(!text.includes('UpdateVariable'))throw Error('missing text');commands[0].args[1]='20';commands.push({type:'add',args:['\"coins\"','1'],reason:'extra',full_match:'extra'});});
            eventOn(Mvu.events.SINGLE_VARIABLE_UPDATED,(data,path,old,value)=>{data.trail.push(path+':'+old+'>'+value);});
            eventOn(Mvu.events.VARIABLE_UPDATE_ENDED,(data,old)=>{if(old.stat_data.coins!==1)throw Error('wrong old');data.stat_data.coins=9;});
            eventOn(Mvu.events.BEFORE_MESSAGE_UPDATE,ctx=>{ctx.message_content+=' [status]';});
        """.trimIndent()
        val config = cfg(schema,handlers)
        val message = RpMvu.complete(config,UIMessage.assistant("A path opens\n$model"),advanced=true)
        assertEquals(0,message.rpMvuPendingFrom)
        assertEquals(JsonPrimitive(1),native(message,config)["stat_data"]!!.jsonObject["coins"])
        val id=message.id.toString()
        val result=TavernRuntime.dispatch(config,config.tavernHistory(listOf(message)).messages,TavernRuntime.MESSAGE_RECEIVED,
            args=JsonArray(listOf(JsonPrimitive(0))),mvuData=mapOf(id to native(message,config)),mvuPhase=phase(message,config),nativeWritableId=id)
        assertTrue(result.errors.toString(),result.errors.isEmpty());assertFalse(result.mvuAborted)
        assertEquals(JsonPrimitive(9),result.nativeMvuState?.get("coins"))
        assertEquals(JsonArray(listOf(JsonPrimitive("coins:2>10"))),result.nativeMvuState?.get("trail"))
        assertTrue(result.mvuDiagnostics.any { it.contains("Command 2") })
        assertEquals("A path opens [status]",result.nativeMessageContent?.trim())
        assertTrue(result.state.registeredSchemas.values.any { it["mvu"]==JsonPrimitive(true) })
    }

    @Test(timeout = 20000) fun openingYamlAndActualZodDefaultsInitializeWithoutModelCommand() = runBlocking {
        val initial=RpMvu.initialValues("""coins: '3'
name: Student""")
        val config=cfg(schema,"eventOn(Mvu.events.VARIABLE_INITIALIZED,(data,swipe)=>{data.stat_data.name='start'+swipe;});").let {
            it.copy(extensions=it.extensions.copy(mvu=it.extensions.mvu.copy(initialValues=initial)))
        }
        val opening=UIMessage.assistant("Opening <StatusPlaceHolderImpl/>").copy(isRpOpening=true,isSynthetic=true)
        val id=opening.id.toString();val plan=phase(opening,config)
        assertTrue(plan.plan!!.initialized);assertTrue(plan.plan!!.commands.isEmpty())
        val result=TavernRuntime.dispatch(config,config.tavernHistory(listOf(opening)).messages,TavernRuntime.INIT,
            mvuData=mapOf(id to native(opening,config)),mvuPhase=plan,nativeWritableId=id)
        assertFalse(result.mvuAborted);assertTrue(result.errors.toString(),result.errors.isEmpty())
        assertEquals(JsonPrimitive(3),result.nativeMvuState?.get("coins"));assertEquals(JsonArray(emptyList()),result.nativeMvuState?.get("trail"))
        assertEquals(JsonPrimitive("start0"),result.nativeMvuState?.get("name"))
        val chosen=opening.copy(rpMvuInteractiveState=result.nativeMvuState,rpMvuInteractiveAfterBlocks=0)
        val other=UIMessage.assistant("Different opening").copy(isRpOpening=true,isSynthetic=true)
        assertEquals(JsonPrimitive("start0"),native(chosen,config)["stat_data"]!!.jsonObject["name"])
        assertEquals(JsonPrimitive("Student"),native(other,config)["stat_data"]!!.jsonObject["name"])
    }

    @Test(timeout = 20000) fun actualSchemaValidatesPageMutationAndRejectsBadCandidate() = runBlocking {
        val config=cfg("registerMvuSchema(z.object({coins:z.coerce.number().min(0).max(10),trail:z.array(z.string()).default([])}));")
        val msg=UIMessage.assistant("Page");val id=msg.id.toString();val history=config.tavernHistory(listOf(msg)).messages
        fun candidate(value: JsonElement)=buildJsonObject { put("stat_data",buildJsonObject { put("coins",value) }) }
        val ok=TavernRuntime.dispatch(config,history,TavernRuntime.MVU_PAGE_VALIDATE,mvuData=mapOf(id to candidate(JsonPrimitive("7"))),nativeWritableId=id)
        assertTrue(ok.errors.toString(),ok.errors.isEmpty());assertEquals(JsonPrimitive(7),ok.nativeMvuState?.get("coins"))
        val no=TavernRuntime.dispatch(config,history,TavernRuntime.MVU_PAGE_VALIDATE,mvuData=mapOf(id to candidate(JsonPrimitive(-2))),nativeWritableId=id)
        assertTrue(no.mvuAborted);assertNull(no.nativeMvuState);assertTrue(no.errors.isNotEmpty())
    }

    @Test fun pendingModelBlocksSurviveSerializationAndDoNotLeakIntoReplayOrSibling() {
        val old=RpMvu.complete(rp,UIMessage.assistant("text\n$model"),advanced=true)
        val restored=Json.decodeFromString(UIMessage.serializer(),Json.encodeToString(UIMessage.serializer(),old))
        assertEquals(0,restored.rpMvuPendingFrom);assertEquals(JsonPrimitive(1),native(restored,rp)["stat_data"]!!.jsonObject["coins"])
        val accepted=restored.copy(rpMvuPendingFrom=null,rpMvuInteractiveAfterBlocks=restored.rpMvuUpdates.size,
            rpMvuInteractiveState=buildJsonObject { put("coins",8);put("trail",JsonArray(emptyList())) })
        assertEquals(JsonPrimitive(8),native(accepted,rp)["stat_data"]!!.jsonObject["coins"])
        val oldSnapshot=UIMessage.assistant("historical").copy(rpMvuUpdates=listOf("<UpdateVariable>_.set('coins',5);</UpdateVariable>"))
        assertNull(oldSnapshot.rpMvuPendingFrom);assertEquals(JsonPrimitive(5),native(oldSnapshot,rp)["stat_data"]!!.jsonObject["coins"])
    }

    @Test(timeout = 20000) fun malformedAndAbortDoNotRunMisleadingPostEventsOrLeakVars() = runBlocking {
        val config=cfg("eventOn(Mvu.events.COMMAND_PARSED,()=>{throw Error('abort');});eventOn(Mvu.events.VARIABLE_UPDATE_ENDED,()=>insertOrAssignVariables({bad:true}));")
        val message=RpMvu.complete(config,UIMessage.assistant("text\n$model"),advanced=true);val id=message.id.toString()
        val result=TavernRuntime.dispatch(config,config.tavernHistory(listOf(message)).messages,TavernRuntime.MESSAGE_RECEIVED,
            mvuData=mapOf(id to native(message,config)),mvuPhase=phase(message,config),nativeWritableId=id)
        assertTrue(result.mvuAborted);assertEquals(JsonPrimitive(1),result.nativeMvuState?.get("coins"));assertNull(result.state.promptBindings()["bad"])
    }

    @Test fun approvedKnownSchemaInterfaceLocalizesWithoutPermittingUnknownRemoteImport() {
        assertTrue(RpTavernImporter.blockedReasons(schema).isEmpty())
        assertFalse(TavernSchemaSource.localize(schema).contains("https://"))
        assertTrue(RpTavernImporter.blockedReasons("import {x} from 'https://unknown.example/mod.js';").isNotEmpty())
    }
    @Test(timeout = 20000) fun pluginRevocationDuringScriptRunKeepsPendingFloorInert() = runBlocking {
        val config=cfg("eventOn(Mvu.events.VARIABLE_UPDATE_STARTED, v=>{v.stat_data.coins=99;});")
        val msg=RpMvu.complete(config,UIMessage.assistant("text\n$model"),advanced=true);val id=msg.id.toString()
        var checks=0
        val result=TavernRuntime.dispatch(config,config.tavernHistory(listOf(msg)).messages,TavernRuntime.MESSAGE_RECEIVED,
            mvuData=mapOf(id to native(msg,config)),mvuPhase=phase(msg,config),nativeWritableId=id,
            pluginAvailable={ ++checks < 3 })
        assertNull(result.nativeMvuState);assertEquals(config.extensions.tavernRuntimeState,result.state)
        assertEquals(0,msg.rpMvuPendingFrom);assertEquals(JsonPrimitive(1),native(msg,config)["stat_data"]!!.jsonObject["coins"])
    }

    @Test(timeout = 15000) fun emptyPendingAnchorResolvesWithoutInventingModelUpdateEvents() = runBlocking {
        val config=cfg("eventOn(Mvu.events.VARIABLE_UPDATE_STARTED,()=>{throw Error('no command');});")
        val msg=UIMessage.assistant("No update").copy(rpMvuPendingFrom=0);val id=msg.id.toString()
        val plan=phase(msg,config);assertTrue(plan.plan!!.resolveOnly)
        val result=TavernRuntime.dispatch(config,config.tavernHistory(listOf(msg)).messages,TavernRuntime.MESSAGE_RECEIVED,
            mvuData=mapOf(id to native(msg,config)),mvuPhase=plan,nativeWritableId=id)
        assertTrue(result.errors.toString(),result.errors.isEmpty());assertFalse(result.mvuAborted);assertEquals(JsonPrimitive(1),result.nativeMvuState?.get("coins"))
    }
}
