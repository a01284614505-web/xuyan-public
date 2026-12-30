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

internal fun sampleTavernPreset(): RpPreset = RpImporter.importPreset("""
    {
      "prompts":[
        {"identifier":"old","name":"Old","content":"OLD TEXT","role":"system","extra":{"section":"example"}},
        {"identifier":"new","name":"New","content":"NEW TEXT","role":"system"},
        {"identifier":"unused","name":"Unused","content":"UNUSED TEXT","role":"system"},
        {"identifier":"chatHistory","name":"History","marker":true}
      ],
      "prompt_order":[
        {"character_id":100001,"order":[{"identifier":"old","enabled":true},{"identifier":"new","enabled":false},{"identifier":"chatHistory","enabled":true}]},
        {"character_id":100000,"order":[{"identifier":"old","enabled":true}]}
      ],
      "temperature":0.7,"api_key":"do-not-expose","extensions":{"private_data":{"content":"do-not-expose"}}
    }
""".trimIndent())

class TavernPresetBridgeTest {
    private val conversationId = Uuid.random().toString()
    private val preset = sampleTavernPreset()
    private val history = listOf(UIMessage.user("Hello"), UIMessage.assistant("World"))
    private val rows = history.map { TavernScriptMessage(it.id.toString(), if (it == history.first()) "user" else "assistant", it.toText()) }

    @Test fun browserProjectionIsTailOnlyAndReportsAuthorizedFailures() {
        val config = RpConfig(enabled = true, preset = preset, extensions = RpExtensions(
            interactiveHtml = true, tavernPagePresetConversation = conversationId))
        fun project(rp: RpConfig = config, id: String? = conversationId, interactive: Boolean = true,
            messages: List<UIMessage> = history) = TavernPageReader.browserData(rp, messages, false, interactive, id)
        val invalid = config.copy(preset = preset.copy(selectedOrder = null))
        val large = config.copy(preset = preset.copy(entries = preset.entries.map {
            if (it.identifier == "old") it.copy(content = "x".repeat(1_000_001)) else it
        }))
        assertEquals(TavernPresetBridge.snapshot(basicRpPreset()), project(config.copy(preset = null))["preset"])
        for (r in listOf(config, invalid, large)) {
            for (data in listOf(project(r, interactive = false), project(r, "other"), project(r, null),
                project(r, messages = history.take(1)), project(r.copy(extensions = r.extensions.copy(interactiveHtml = false))))) {
                assertFalse("preset" in data || "presetError" in data)
            }
        }
        assertTrue(project(invalid).getValue("presetError").jsonPrimitive.content.contains("顺序"))
        assertTrue(project(large).getValue("presetError").jsonPrimitive.content.contains("1 MB"))
        val plan = TavernBrowserPlan("<p>Example</p>", emptyMap(), emptyList(), emptyList(), "test")
        fun payload(data: JsonObject, interactive: Boolean): JsonObject {
            val bytes = plan.frame(data, "fixture", interactive, "").getValue("frame.html").bytes
            val encoded = org.jsoup.Jsoup.parse(bytes.decodeToString()).getElementById("xuyan-browser-data")!!.data()
            return Json.parseToJsonElement(java.util.Base64.getDecoder().decode(encoded).decodeToString()).jsonObject
        }
        assertEquals(TavernPresetBridge.snapshot(preset), payload(project(), true)["preset"])
        assertFalse("preset" in payload(project(), false))
    }

    private fun config(code: String, granted: Boolean = true): RpConfig {
        val imported = RpTavernImporter.parse(buildJsonObject {
            put("type","script"); put("name","synthetic test"); put("content",code)
            put("buttons",buildJsonArray { add(buildJsonObject { put("name","Switch"); put("visible",true) }) })
        }).scripts.single()
        return RpConfig(enabled = true, preset = preset, extensions = RpExtensions(tavernScripts =
            listOf(imported.copy(enabled = true, presetEditConversation = conversationId.takeIf { granted }))))
    }

    @Test fun projectionIsSelectedTypedAndCredentialFree() {
        val snapshot = TavernPresetBridge.snapshot(preset)
        assertEquals(listOf("old","new","chatHistory"), snapshot["prompts"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        assertEquals("unused",snapshot["prompts_unused"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(false),snapshot["prompts"]!!.jsonArray[1].jsonObject["enabled"])
        assertFalse(snapshot.toString().contains("do-not-expose"))
        assertEquals(JsonPrimitive(0.7),snapshot["settings"]!!.jsonObject["temperature"])
        assertNull(snapshot["prompts"]!!.jsonArray.last().jsonObject["content"])
        assertNull(TavernPresetBridge.pageSnapshot(RpConfig(enabled=true,preset=preset),conversationId))
    }

    @Test(timeout = 30_000) fun actualApprovedHelperButtonChangesSelectedPresetAndNextRequest() = runBlocking {
        val code = """
            eventOn(getButtonEvent('Switch'), async () => {
              const active = getPreset('in_use');
              if (active.prompts.find(p => p.id === 'new').enabled) return;
              await TavernHelper.updatePresetWith('in_use', p => {
                  p.prompts.find(q => q.id === 'old').enabled = false;
                  p.prompts.find(q => q.id === 'new').enabled = true;
                  p.prompts.find(q => q.id === 'new').content = 'A DIFFERENT MODEL REQUEST';
                  const unused = p.prompts_unused.shift();
                  unused.enabled = true;
                  p.prompts.unshift(unused);
                  p.prompts.unshift({id:'created',name:'Added',enabled:true,role:'system',content:'CREATED TEXT',position:{type:'relative'}});
                  return p;
              });
              insertOrAssignVariables({switched:true},{type:'chat'});
            });
        """.trimIndent()
        val conf = config(code)
        val initial = TavernRuntime.dispatch(conf,rows,TavernRuntime.INIT,conversationId=conversationId)
        assertTrue(initial.errors.toString(),initial.errors.isEmpty()); assertNull(initial.preset)
        val ready = conf.copy(extensions=conf.extensions.copy(tavernRuntimeState=initial.state))
        val clicked = TavernRuntime.dispatch(ready,rows,TavernRuntime.buttonEvent("Switch"),
            targetScriptId=ready.extensions.tavernScripts.single().id,conversationId=conversationId)
        assertTrue(clicked.errors.toString(),clicked.errors.isEmpty())
        val changed = requireNotNull(clicked.preset)
        assertEquals(preset.orders.single { it.id=="100000" },changed.orders.single { it.id=="100000" })
        val saved = TavernPresetBridge.install(conf, changed).withTavernCheckpoint(conf.tavernHistory(history),rows.size,clicked.state)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(saved))
        val actual = assembleRpRequest(restored.tavernForPrompt(history), history)
        assertEquals(listOf("CREATED TEXT","UNUSED TEXT","A DIFFERENT MODEL REQUEST"),actual.messages.take(3).map { it.toText() })
        assertTrue(actual.messages.none { it.toText()=="OLD TEXT" })
        assertEquals("true",restored.tavernState(history).promptBindings()["switched"])
        val repeat = TavernRuntime.dispatch(restored.copy(extensions=restored.extensions.copy(tavernRuntimeState=restored.tavernState(history))),
            rows,TavernRuntime.buttonEvent("Switch"),targetScriptId=restored.extensions.tavernScripts.single().id,conversationId=conversationId)
        assertTrue(repeat.errors.isEmpty()); assertNull(repeat.preset)
        assertEquals(preset.entries.first().content,"OLD TEXT")
    }

    @Test(timeout = 30_000) fun noGrantWrongConversationAndUnknownHostSettingsFailAtomically() = runBlocking {
        val sources = listOf(
            "insertOrAssignVariables({bad:true}); await updatePresetWith('in_use', p => p);" to "wrong",
            "insertOrAssignVariables({bad:true}); await setPreset('in_use',{settings:{temperature:50}});" to conversationId,
            "insertOrAssignVariables({bad:true}); await updatePresetWith('other',p=>p);" to conversationId,
            "insertOrAssignVariables({bad:true}); await updatePresetWith('in_use',p=>{p.prompts.push(p.prompts[0]);return p;});" to conversationId
        )
        for ((source,id) in sources) {
            val conf = config(source)
            val result = TavernRuntime.dispatch(conf,rows,TavernRuntime.INIT,conversationId=id)
            assertTrue(result.errors.toString(),result.errors.isNotEmpty())
            assertTrue(result.state.variables.isEmpty()); assertNull(result.preset)
        }
        val imported = config(sources.first().first,granted=false)
        val denied = TavernRuntime.dispatch(imported,rows,TavernRuntime.INIT,conversationId=conversationId)
        assertTrue(denied.errors.isNotEmpty()); assertNull(denied.preset)
        val forged = TavernRuntime.dispatch(imported,rows,TavernRuntime.INIT,conversationId=conversationId,
            evaluator={_,_->buildJsonObject { put("result", """{"variables":{},"presetPatch":{"order":[]},"once":[],"buttons":[]}""") }.toString()})
        assertTrue(forged.errors.isNotEmpty()); assertNull(forged.preset)
    }

    @Test fun typedPagePatchGatesCurrentConversationAndPreservesOtherOrder() {
        val id = Uuid.parse(conversationId)
        val rp = RpConfig(enabled=true,preset=preset,extensions=RpExtensions(interactiveHtml=true,tavernPagePresetConversation=conversationId))
        val conv = Conversation.ofId(id,messages=history.map { MessageNode(messages=listOf(it)) })
            .copy(config=ConversationConfig(rp=rp))
        val snapshot = TavernPresetBridge.pageSnapshot(rp,conversationId)
        assertNotNull(snapshot)
        assertNull(TavernPresetBridge.pageSnapshot(rp,"different"))
        val valid = TavernPageMutation(preset=buildJsonObject {
            put("order",JsonArray(listOf(buildJsonObject { put("id","new");put("enabled",true) },
                buildJsonObject { put("id","chatHistory");put("enabled",true) })))
        })
        assertEquals(valid,TavernPageMutation.parse(buildJsonObject { put("preset",valid.preset!!) }))
        assertNotNull(TavernBrowserProtocol.parse(buildJsonObject {
            put("v",1);put("session","synthetic");put("kind","proposal");put("seq",1)
            put("mutation",buildJsonObject { put("preset",valid.preset!!) })
        }.toString(),"synthetic",true))
        assertFalse(conv.copy(createAt=conv.createAt.plusSeconds(1)).matchesTavernPage(conv,history.last().id))
        val updated = conv.applyTavernPageMutation(history.last().id,valid)
        assertFalse(updated.matchesTavernPage(conv,history.last().id))
        assertEquals(listOf("new","chatHistory"),updated.config!!.rp.preset!!.orders.first().items.map{it.identifier})
        assertEquals(preset.orders[1], updated.config!!.rp.preset!!.orders[1])
        val denied = conv.copy(config=ConversationConfig(rp=rp.copy(extensions=rp.extensions.copy(tavernPagePresetConversation=null))))
        assertTrue(runCatching { denied.applyTavernPageMutation(history.last().id,valid) }.isFailure)
        assertTrue(runCatching { TavernPresetBridge.apply(preset,buildJsonObject { put("remove",JsonArray(listOf(JsonPrimitive("old")))) }) }.isFailure)
        assertTrue(runCatching { TavernPresetBridge.apply(preset,buildJsonObject { put("settings",JsonObject(emptyMap())) }) }.isFailure)
        assertEquals("OLD TEXT",conv.config!!.rp.preset!!.entries.first().content)
    }

    @Test fun scriptPatchMustLeaveReadableSnapshotOrRollBackAllState() = runBlocking {
        fun size(value: RpPreset) = TavernPresetBridge.snapshot(value).toString().encodeToByteArray().size
        val limit = TavernPresetBridge.MAX_SNAPSHOT_BYTES
        val padding = "x".repeat(limit - size(preset) - 3)
        val big = preset.copy(entries=preset.entries.map {
            if (it.identifier == "old") it.copy(content=it.content + padding) else it
        })
        assertEquals(limit - 3, size(big))
        val config = config("insertOrAssignVariables({level:2})").copy(preset=big)
        // Inject only the evaluator result. Exercise dispatch, real delta decoding and state commit.
        suspend fun change(suffix: String) = TavernRuntime.dispatch(config, rows, TavernRuntime.INIT,
            conversationId=conversationId, evaluator={ _, _ ->
                val result = """{"variables":{"chat":{"level":2}},"once":["done"],"buttons":[],
                    "presetPatch":{"entries":[{"id":"new","name":"New","role":"system",
                    "position":{"type":"relative"},"content":"NEW TEXT$suffix"}]}}"""
                buildJsonObject { put("result", result) }.toString()
            })
        val rejected = change("界!")
        assertTrue(rejected.errors.toString(), rejected.errors.values.any { "1 MB" in it })
        assertNull(rejected.preset)
        assertTrue(rejected.state.variables.isEmpty() && rejected.state.once.isEmpty() && rejected.state.initialized.isEmpty())
        val accepted = change("界")
        assertTrue(accepted.errors.toString(), accepted.errors.isEmpty())
        assertEquals(limit, size(requireNotNull(accepted.preset)))
        assertEquals(JsonPrimitive(2), accepted.state.variables.getValue("chat")["level"])
    }

    @Test fun largeProjectionSupportsSmallOrderPatchWithoutRetransmittingPromptContent() {
        val big = preset.copy(entries=preset.entries.map { if (it.identifier=="old") it.copy(content="a".repeat(350000)) else it })
        assertTrue(TavernPresetBridge.snapshot(big).toString().length > 262144)
        val changed = TavernPresetBridge.apply(big,buildJsonObject {
            put("order",JsonArray(listOf(buildJsonObject { put("id","old");put("enabled",false) })))
        })
        assertEquals(350000,changed.entries.first().content.length)
        assertFalse(changed.orders.first().items.single().enabled)
        assertEquals(big.orders[1],changed.orders[1])
    }
}
