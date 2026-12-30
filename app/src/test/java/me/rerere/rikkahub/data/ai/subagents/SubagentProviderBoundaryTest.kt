package me.rerere.rikkahub.data.ai.subagents

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.BudgetPromptSource
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.datastore.requireChatProvider
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.NetworkSetting
import org.junit.Assert.*
import org.junit.Test

class SubagentProviderBoundaryTest {
    @Test fun queuedDispatchRequiresASingleEnabledOwnerAndUnchangedCredentials() {
        val model = Model(modelId = "synthetic")
        val owner = ProviderSetting.OpenAI(models = listOf(model), apiKey = "fixture")
        assertSame(owner, model.requireChatProvider(listOf(owner)))
        assertNotEquals(owner, model.requireChatProvider(listOf(owner.copy(apiKey = "rotated"))))
        for (providers in listOf(
            emptyList(), listOf(owner.copy(enabled = false)), listOf(owner, owner.copy(name = "duplicate")),
            listOf(owner.copy(models = listOf(model, model))), listOf(owner.copy(models = listOf(model.copy(modelId = "other")))),
            listOf(owner.copy(models = listOf(model.copy(providerOverwrite = ProviderSetting.OpenAI())))),
        )) {
            assertTrue(runCatching { model.requireChatProvider(providers) }.isFailure)
        }
    }

    @Test fun revokedChildAndOversizedDependenciesNeverReachProvider() = runBlocking {
        var calls = 0
        val provider = fakeProvider { _, _, _ -> calls++; UIMessage.assistant("unexpected") }
        for (enabled in listOf(false, true)) {
            val failure = runCatching {
                runIsolatedChild(
                    SubagentTask("a", "task"),
                    if (enabled) listOf(SubagentResult("b", SubagentStatus.SUCCEEDED, result = "x".repeat(256))) else emptyList(),
                    SubagentSettings(enabled = true, contextCharacters = 256),
                    Model(modelId = "fake"), ProviderSetting.OpenAI(enabled = enabled), provider, Assistant(), BudgetPromptSource(),
                )
            }
            assertTrue(failure.isFailure)
        }
        assertEquals(0, calls)
    }

    @Test fun `delegate only available when enabled for standard tool capable chat`() {
        val model = Model(modelId = "fake", abilities = listOf(ModelAbility.TOOL))
        val enabled = SubagentSettings(enabled = true)
        assertTrue(canDelegateSubagents(enabled, model, false))
        assertFalse(canDelegateSubagents(enabled, model, true))
        assertFalse(canDelegateSubagents(enabled.copy(enabled = false), model, false))
        assertFalse(canDelegateSubagents(enabled, model.copy(persistentReasoning = true), false))
        assertFalse(canDelegateSubagents(enabled, model.copy(abilities = emptyList()), false))
    }

    @Test fun `child provider receives same model and isolated read only text context`() = runBlocking {
        val model = Model(modelId = "fake", abilities = listOf(ModelAbility.TOOL),
            tools = setOf(BuiltInTools.Search), customHeaders = listOf(CustomHeader("X-Test", "fake")),
            customBodies = listOf(CustomBody("tools", JsonPrimitive("unsafe"))))
        val captured = mutableListOf<Triple<ProviderSetting, List<UIMessage>, TextGenerationParams>>()
        val provider = fakeProvider { setting, messages, params ->
            captured += Triple(setting, messages, params)
            UIMessage.assistant("child result")
        }
        val setting = ProviderSetting.OpenAI()
        val task = SubagentTask("a", "Compare concepts", "small provided context")
        val policy = SubagentSettings(enabled = true)
        val assistant = Assistant(systemPrompt = "unrelated parent system prompt")
        repeat(2) {
            val result = runIsolatedChild(task, emptyList(), policy, model, setting, provider, assistant, BudgetPromptSource())
            assertEquals("child result", result)
        }
        assertEquals(2, captured.size)
        assertNotEquals(captured[0].third.sessionId, captured[1].third.sessionId)
        for ((usedSetting, messages, params) in captured) {
            assertEquals(setting, usedSetting)
            assertEquals(listOf(MessageRole.SYSTEM, MessageRole.USER), messages.map { it.role })
            assertTrue(messages.last().toText().contains("small provided context"))
            assertFalse(messages.any { it.toText().contains("unrelated parent system prompt") })
            assertEquals(model.id, params.model.id)
            assertEquals(model.modelId, params.model.modelId)
            assertEquals(model.customHeaders, params.customHeaders)
            assertTrue(params.tools.isEmpty())
            assertTrue(params.model.tools.isEmpty())
            assertTrue(params.customBody.isEmpty())
            assertTrue(params.model.customBodies.isEmpty())
            assertFalse(params.persistentReasoning)
        }
    }

    @Test fun `unexpected child tool results are rejected not dispatched`() = runBlocking {
        var calls = 0
        val provider = fakeProvider { _, _, _ ->
            calls++
            UIMessage.assistant("").copy(parts = listOf(UIMessagePart.Tool("x", "dangerous_tool", "{}")))
        }
        val failure = runCatching {
            runIsolatedChild(SubagentTask("a", "a"), emptyList(), SubagentSettings(enabled = true),
                Model(modelId = "fake"), ProviderSetting.OpenAI(), provider, Assistant(), BudgetPromptSource())
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, calls)
    }

    @Test fun `named worker receives only its own role and supplied task`() = runBlocking {
        val captured = mutableListOf<Pair<List<UIMessage>, TextGenerationParams>>()
        val provider = fakeProvider { _, messages, params ->
            captured += messages to params
            UIMessage.assistant("done")
        }
        val assistant = Assistant(systemPrompt = "Member-specific role",
            customHeaders = listOf(CustomHeader("X-Member", "synthetic")))
        runIsolatedChild(SubagentTask("member", "Review", "explicit data"), emptyList(),
            SubagentSettings(enabled = true), Model(modelId = "synthetic-member"),
            ProviderSetting.OpenAI(), provider, assistant, BudgetPromptSource(), memberPrompt = assistant.systemPrompt)
        assertEquals(1, captured.size)
        val (messages, params) = captured.single()
        assertTrue(messages.first().toText().contains("Member-specific role"))
        assertTrue(messages.last().toText().contains("explicit data"))
        assertEquals("synthetic-member", params.model.modelId)
        assertEquals(assistant.customHeaders, params.customHeaders)
        assertTrue(params.tools.isEmpty())
        assertTrue(params.model.tools.isEmpty())
        assertTrue(params.customBody.isEmpty())
    }

    @Test fun `revoked named worker does not contact provider`() = runBlocking {
        var calls = 0
        val provider = fakeProvider { _, _, _ -> calls++; UIMessage.assistant("unexpected") }
        val failure = runCatching {
            runIsolatedChild(SubagentTask("member", "goal"), emptyList(), SubagentSettings(enabled = true),
                Model(modelId = "fake"), ProviderSetting.OpenAI(), provider, Assistant(), BudgetPromptSource(),
                memberRouteValid = { false })
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(0, calls)
    }

    @Test fun `member binding changes with configuration without exposing secrets`() {
        val route = SubagentMemberRoute(Assistant(systemPrompt = "role"), Model(modelId = "fake"),
            ProviderSetting.OpenAI(), false)
        assertEquals(route.token(), route.token())
        assertNotEquals(route.token(), route.copy(assistant = route.assistant.copy(systemPrompt = "other role")).token())
        assertNotEquals(route.token(), route.copy(clockAllowed = true).token())
        assertTrue(route.token().matches(Regex("[0-9a-f]{64}")))
    }

    @Test fun `approved roster selects distinct assistants models and providers, never parent fallback`() {
        val first = Model(modelId = "member-a", abilities = listOf(ModelAbility.TOOL))
        val second = Model(modelId = "member-b")
        val a = Assistant(name = "reviewer", chatModelId = first.id)
        val b = Assistant(name = "writer", chatModelId = second.id)
        val outside = Assistant(name = "not approved", chatModelId = first.id)
        val providerA = ProviderSetting.OpenAI(apiKey = "fixture-a", models = listOf(first), name = "route-a")
        val providerB = ProviderSetting.OpenAI(apiKey = "fixture-b", models = listOf(second), name = "route-b")
        val policy = SubagentSettings(enabled = true, memberAssistantIds = setOf(a.id.toString(), b.id.toString()),
            memberClockIds = setOf(a.id.toString(), b.id.toString()))
        val settings = Settings(assistants = listOf(a, b, outside), providers = listOf(providerA, providerB),
            networkSetting = NetworkSetting(subagents = policy))
        val roster = resolveSubagentMembers(settings)
        val keyA = roster.entries.single { it.value.assistant.id == a.id }.key
        val keyB = roster.entries.single { it.value.assistant.id == b.id }.key
        val tasks = listOf(SubagentTask("a", "Review", member = keyA),
            SubagentTask("b", "Write", member = keyB), SubagentTask("default", "Parent model"))
        val routes = resolveSubagentTaskRoutes(tasks, roster)
        assertEquals(2, roster.size)
        assertEquals(first.id, routes.getValue("a")?.model?.id)
        assertEquals(second.id, routes.getValue("b")?.model?.id)
        assertEquals(providerA, routes.getValue("a")?.provider)
        assertEquals(providerB, routes.getValue("b")?.provider)
        assertTrue(routes.getValue("a")?.clockAllowed == true)
        assertFalse(routes.getValue("b")?.clockAllowed == true)
        assertNull(routes.getValue("default"))
        assertTrue(runCatching { resolveSubagentTaskRoutes(listOf(SubagentTask("bad", "Work", member = "stale")), roster) }.isFailure)
        val rotated = settings.copy(providers = listOf(providerA.copy(apiKey = "fixture-rotated"), providerB))
        assertFalse(resolveSubagentMembers(rotated).containsKey(keyA))
        val disabled = settings.copy(networkSetting = NetworkSetting(subagents = policy.copy(enabled = false)))
        assertTrue(resolveSubagentMembers(disabled).isEmpty())
        assertTrue(runCatching { resolveSubagentTaskRoutes(tasks, resolveSubagentMembers(disabled)) }.isFailure)
    }

    @Test fun `new roster settings survive serialization and legacy defaults are closed`() {
        val policy = SubagentSettings(enabled = true, memberAssistantIds = setOf("member-a"), memberClockIds = setOf("member-a"))
        assertEquals(policy, subagentJson.decodeFromString<SubagentSettings>(subagentJson.encodeToString(policy)))
        val old = subagentJson.decodeFromString<SubagentSettings>("""{"enabled":true}""")
        assertTrue(old.memberAssistantIds.isEmpty())
        assertTrue(old.memberClockIds.isEmpty())
    }

    private fun fakeProvider(run: (ProviderSetting, List<UIMessage>, TextGenerationParams) -> UIMessage) =
        object : Provider<ProviderSetting> {
            override suspend fun listModels(providerSetting: ProviderSetting) = emptyList<Model>()
            override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>, params: TextGenerationParams) =
                TextGenerationResult("fake", "fake", run(providerSetting, messages, params), finishReason = "stop")
            override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>, params: TextGenerationParams): Flow<StreamChunk> =
                error("Worker should use exactly one non-streaming request")
        }
}
