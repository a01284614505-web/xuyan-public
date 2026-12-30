package me.rerere.rikkahub.data.model

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.rp.*
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationConfigTest {
    @Test fun twoSavesSurviveDefaultAndAssistantChanges() = runBlocking {
        fun role(name: String) = RpConfig(true, basicRpPreset()).withCard(
            RpCharacterCard("2", RpProfile(character = name, description = "ROLE_$name"), source = JsonObject(emptyMap())),
        )
        val first = assistant.copy(rp = role("A"))
        val second = assistant.copy(id = Uuid.random(), rp = RpConfig())
        val original = settings(first).copy(assistants = listOf(first, second))
        val left = conversation(first).bindConfig(original, inheritRp = true)
        val right = conversation(first).bindConfig(original, inheritRp = true)
        val changed = original.copy(assistantId = second.id, assistants = listOf(first.copy(rp = role("B")), second))
        val edited = left.withRpDraft(role("C"), first.presetMessages)
        val fresh = conversation(first).bindConfig(changed, inheritRp = true)
        assertFalse(conversation(second).bindConfig(changed, inheritRp = true).config!!.rp.enabled)
        for ((save, expected) in listOf(edited to "C", right to "A", fresh to "B", right to "A")) {
            val snapshot = JsonInstant.decodeFromString<ConversationConfig>(JsonInstant.encodeToString(checkNotNull(save.config)))
            val rp = save.copy(config = snapshot).bindConfig(changed).config!!.rp
            val sent = assembleRpRequest(rp, listOf(UIMessage.user("turn"))).messages.map { it.toText() }
            assertEquals(listOf("ROLE_$expected"), sent.filter { it.startsWith("ROLE_") })
        }
    }

    private val modelA = Model(modelId = "model-a", displayName = "Model A", tools = setOf(BuiltInTools.Search))
    private val modelB = Model(modelId = "model-b", displayName = "Model B")
    private val mcpServer = Uuid.random()
    private val workspace = Uuid.random()
    private val injection = Uuid.random()
    private val lorebook = Uuid.random()

    private val assistant = Assistant(
        chatModelId = modelA.id,
        reasoningLevel = ReasoningLevel.HIGH,
        enableWebSearch = true,
        mcpServers = setOf(mcpServer),
        workspaceId = workspace,
        enabledSkills = setOf("skill"),
        modeInjectionIds = setOf(injection),
        lorebookIds = setOf(lorebook),
    )

    private fun settings(assistant: Assistant = this.assistant) = Settings(
        assistantId = assistant.id,
        assistants = listOf(assistant),
        chatModelId = modelB.id,
        providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA, modelB))),
        mcpServers = listOf(McpServerConfig.StreamableHTTPServer(id = mcpServer)),
        modeInjections = listOf(PromptInjection.ModeInjection(id = injection)),
        lorebooks = listOf(Lorebook(id = lorebook)),
    )

    private fun conversation(assistant: Assistant = this.assistant) = Conversation(
        assistantId = assistant.id,
        messageNodes = emptyList(),
    )

    @Test
    fun conversationOnlyRpRetainsActiveSlotsAcrossReloadAndModelRemoval() = runBlocking {
        val longText = "星".repeat(12000)
        val preset = RpImporter.importPreset("""{"prompts":[
            {"identifier":"main","enabled":true,"content":"$longText"},
            {"identifier":"charDescription","marker":true,"enabled":true},
            {"identifier":"charPersonality","marker":true,"enabled":true},
            {"identifier":"scenario","marker":true,"enabled":false},
            {"identifier":"style","role":"user","enabled":true,"content":"STYLE"},
            {"identifier":"chatHistory","marker":true,"enabled":true},
            {"identifier":"plot","enabled":true,"injection_position":1,"injection_depth":0,"content":"PLOT"},
            {"identifier":"far","enabled":true,"injection_position":1,"injection_depth":99,"content":"EARLIEST"},
            {"identifier":"conditional","enabled":true,"injection_trigger":["normal"],"content":"NEVER"}
        ]}""")
        val rp = RpConfig(enabled = true, preset = preset, responsesMergeSystems = true).withCard(
            RpCharacterCard(version = "2", profile = RpProfile(character = "C", description = "DESCRIPTION",
                personality = "PERSONALITY", scenario = "NEVER"), source = JsonObject(emptyMap())))
        assertFalse(assistant.rp.enabled)
        val saved = conversation().bindConfig(settings()).withRpDraft(rp, assistant.presetMessages)
        val json = JsonInstant.encodeToString(checkNotNull(saved.config))
        val changed = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))))
        val bound = saved.copy(config = JsonInstant.decodeFromString<ConversationConfig>(json)).bindConfig(changed)
        val config = checkNotNull(bound.config)
        assertEquals(modelB.id, config.chatModelId)
        assertEquals(rp, config.rp)
        assertFalse(conversation().bindConfig(settings(), inheritRp = true).config!!.rp.enabled)
        val report = assembleRpRequest(config.rp, listOf(UIMessage.user("HISTORY")))
        // A deep active prompt clamps to the earliest short-chat boundary, not skipped.
        assertEquals(listOf(longText, "DESCRIPTION", "PERSONALITY", "STYLE", "EARLIEST", "HISTORY", "PLOT"),
            report.messages.map { it.toText() })
        assertTrue(report.warnings.any { "depth=99" in it })
        assertTrue(report.warnings.any { "conditional" in it })
    }

    @Test
    fun `only explicit new creation inherits default rp and forks retain source snapshot`() {
        val rp = me.rerere.rikkahub.data.rp.RpConfig(enabled = true,
            profile = me.rerere.rikkahub.data.rp.RpProfile(character = "默认角色"))
        val stored = assistant.copy(rp = rp)
        val initialSettings = settings(stored)
        val old = conversation(stored).bindConfig(initialSettings)
        assertFalse(old.config!!.rp.enabled)
        val fresh = conversation(stored).bindConfig(initialSettings, inheritRp = true)
        assertEquals(rp, fresh.config!!.rp)
        val changedSettings = settings(stored.copy(rp = rp.copy(enabled = false)))
        assertEquals(rp, fresh.bindConfig(changedSettings).config!!.rp)
        val message = me.rerere.ai.ui.UIMessage.user("分叉点")
        val source = fresh.updateCurrentMessages(listOf(message))
        val fork = source.fork(message.id, emptySet(), copyFile = { it })!!
        val original = checkNotNull(source.config)
        assertNull(original.storyFork)
        val snapshot = checkNotNull(fork.config)
        assertEquals(original.copy(storyFork = null, rpOpeningConsumed = true), snapshot.copy(storyFork = null))
        assertTrue(snapshot.rpOpeningConsumed)
        assertEquals(StoryFork(source.id, source.messageNodes.single().id, message.id, 1, 1), snapshot.storyFork)
        assertEquals(original, source.config)
        assertEquals(rp, fork.bindConfig(changedSettings).config!!.rp)
    }

    @Test
    fun `assistant edits preserve conversation rp snapshot without changing another conversation`() {
        val rp = me.rerere.rikkahub.data.rp.RpConfig(
            profile = me.rerere.rikkahub.data.rp.RpProfile(user = "会话用户"),
        )
        val ordinary = conversation().bindConfig(settings())
        val bound = ordinary.copy(config = ordinary.config!!.copy(rp = rp))
        val changed = bound.withAssistantUpdate(assistant.copy(chatModelId = modelB.id), settings())
        assertEquals(rp, changed.config?.rp)
        assertFalse(ordinary.config!!.rp.enabled)
        assertEquals("", ordinary.config!!.rp.profile.user)
    }

    @Test
    fun `unstarted conversation follows the assistant`() {
        val conversation = conversation()

        assertSame(assistant, settings().getAssistantOf(conversation))
        assertEquals(modelA, settings().getChatModelOf(conversation))
    }

    @Test
    fun `binding snapshots the assistant configuration`() {
        val bound = conversation().bindConfig(settings())

        assertEquals(
            ConversationConfig(
                chatModelId = modelA.id,
                reasoningLevel = ReasoningLevel.HIGH,
                enableWebSearch = true,
                builtInSearch = true,
                mcpServers = setOf(mcpServer),
                workspaceId = workspace,
                enabledSkills = setOf("skill"),
            ),
            bound.config,
        )
        assertEquals(setOf(injection), bound.modeInjectionIds)
        assertEquals(setOf(lorebook), bound.lorebookIds)
        assertSame(bound, bound.bindConfig(settings(assistant.copy(reasoningLevel = ReasoningLevel.OFF))))
    }

    @Test
    fun `binding resolves the global default model`() {
        val assistant = assistant.copy(chatModelId = null)

        val bound = conversation(assistant).bindConfig(settings(assistant))

        assertEquals(modelB.id, bound.config?.chatModelId)
        assertEquals(false, bound.config?.builtInSearch)
    }

    @Test
    fun `bound conversation ignores later assistant changes`() {
        val bound = conversation().bindConfig(settings())
        val changed = assistant.copy(
            chatModelId = modelB.id,
            reasoningLevel = ReasoningLevel.OFF,
            enableWebSearch = false,
            mcpServers = emptySet(),
            workspaceId = null,
            enabledSkills = emptySet(),
            modeInjectionIds = emptySet(),
            lorebookIds = emptySet(),
            systemPrompt = "changed",
        )

        val resolved = settings(changed).getAssistantOf(bound)

        assertEquals(assistant.copy(systemPrompt = "changed"), resolved)
        assertEquals(modelA, settings(changed).getChatModelOf(bound))
    }

    @Test
    fun `bound built-in search overrides the model switch`() {
        val bound = conversation().bindConfig(settings())
        val disabled = bound.copy(config = bound.config?.copy(builtInSearch = false))
        val withoutModelSearch = settings().copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA.copy(tools = emptySet()), modelB))),
        )

        assertFalse(BuiltInTools.Search in settings().getChatModelOf(disabled)!!.tools)
        assertTrue(BuiltInTools.Search in withoutModelSearch.getChatModelOf(bound)!!.tools)
    }

    @Test
    fun `bound conversation falls back to the assistant model when its model is removed`() {
        val bound = conversation().bindConfig(settings())
        val withoutModelA = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))),
        )

        assertEquals(modelB.id, withoutModelA.getChatModelOf(bound)?.id)
        // 会话上固定的内置搜索开关属于被删掉的模型，不能套到退回的模型上
        assertEquals(modelB, withoutModelA.getChatModelOf(bound))
    }

    @Test
    fun `binding again pins the assistant model once the pinned model is removed`() {
        val bound = conversation().bindConfig(settings())
        val withoutModelA = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))),
        )

        val rebound = bound.bindConfig(withoutModelA)

        assertEquals(bound.config?.copy(chatModelId = modelB.id, builtInSearch = false), rebound.config)
        assertEquals(bound.modeInjectionIds, rebound.modeInjectionIds)
        assertSame(rebound, rebound.bindConfig(withoutModelA))
    }

    @Test
    fun `bound conversation drops references to removed items`() {
        val bound = conversation().bindConfig(settings())
        val emptied = settings().copy(mcpServers = emptyList(), modeInjections = emptyList(), lorebooks = emptyList())

        val resolved = emptied.getAssistantOf(bound)

        assertEquals(emptySet<Uuid>(), resolved.mcpServers)
        assertEquals(emptySet<Uuid>(), resolved.modeInjectionIds)
        assertEquals(emptySet<Uuid>(), resolved.lorebookIds)
    }

    @Test
    fun `chat page update goes to the assistant before the conversation starts`() {
        val conversation = conversation()
        val updated = assistant.copy(reasoningLevel = ReasoningLevel.LOW)

        assertSame(conversation, conversation.withAssistantUpdate(updated, settings()))
        assertSame(updated, updated.withoutConversationFields(conversation, assistant))
    }

    @Test
    fun `chat page update stays on the started conversation`() {
        val bound = conversation().bindConfig(settings())
        val newInjection = Uuid.random()
        val updated = settings().getAssistantOf(bound).copy(
            reasoningLevel = ReasoningLevel.LOW,
            modeInjectionIds = setOf(newInjection),
            quickMessageIds = setOf(Uuid.random()),
        )

        val conversation = bound.withAssistantUpdate(updated, settings())
        val stored = updated.withoutConversationFields(bound, assistant)

        assertEquals(ReasoningLevel.LOW, conversation.config?.reasoningLevel)
        assertEquals(setOf(newInjection), conversation.modeInjectionIds)
        // 不随会话固定的字段仍然写回助手
        assertEquals(assistant.copy(quickMessageIds = updated.quickMessageIds), stored)
    }

    @Test
    fun `switching model follows the new model's built-in search`() {
        val bound = conversation().bindConfig(settings())
        val updated = settings().getAssistantOf(bound).copy(chatModelId = modelB.id)

        val conversation = bound.withAssistantUpdate(updated, settings())

        assertEquals(modelB.id, conversation.config?.chatModelId)
        assertEquals(false, conversation.config?.builtInSearch)
    }

    @Test
    fun `switching workspace resets the working directory`() {
        val bound = conversation().bindConfig(settings()).copy(workspaceCwd = "/workspace/project")
        val assistantView = settings().getAssistantOf(bound)

        val sameWorkspace = bound.withAssistantUpdate(assistantView.copy(reasoningLevel = ReasoningLevel.LOW), settings())
        val otherWorkspace = bound.withAssistantUpdate(assistantView.copy(workspaceId = Uuid.random()), settings())

        assertEquals("/workspace/project", sameWorkspace.workspaceCwd)
        assertNull(otherWorkspace.workspaceCwd)
    }

    @Test
    fun `conversation bound before per-conversation config keeps its own injections`() {
        val conversationInjection = Uuid.random()
        val conversation = conversation().copy(modeInjectionIds = setOf(conversationInjection))

        val bound = conversation.bindConfig(settings())

        // 会话自己绑定过的保留，没绑定过的继承助手
        assertEquals(setOf(conversationInjection), bound.modeInjectionIds)
        assertEquals(setOf(lorebook), bound.lorebookIds)
    }
}
