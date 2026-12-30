package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import me.rerere.ai.agent.*
import me.rerere.ai.provider.*
import me.rerere.ai.ui.*
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.withToolApproval
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpExtensions
import kotlin.uuid.Uuid
import org.junit.Assert.*
import org.junit.Test

class StoryQuestionToolsTest {
    private val model = Model(modelId = "synthetic", abilities = listOf(ModelAbility.TOOL))
    private val id = Uuid.random()
    private val conversation = Conversation(
        id = id, assistantId = Uuid.random(), messageNodes = emptyList(), config = ConversationConfig(
            rp = RpConfig(enabled = true, extensions = RpExtensions(askUserConversation = id.toString()))
        )
    )
    @Test fun explicitGrantDoesNotCopyToForkOrAuthorizeOtherTools() {
        assertEquals(listOf("ask_user"), storyQuestionTools(conversation, model).map { it.name })
        assertTrue(storyQuestionTools(conversation.copy(id = Uuid.random()), model).isEmpty())
        val config = checkNotNull(conversation.config)
        assertTrue(storyQuestionTools(conversation.copy(config = config.copy(
            rp = config.rp.copy(enabled = false), wasStory = true)), model).isEmpty())
        assertTrue(storyQuestionTools(conversation.copy(config = config.copy(
            rp = config.rp.copy(extensions = RpExtensions(interactiveHtml = true)))), model).isEmpty())
        assertTrue(storyQuestionTools(conversation, model.copy(abilities = emptyList())).isEmpty())
        assertTrue(storyQuestionTools(conversation, model.copy(persistentReasoning = true)).isEmpty())
    }

    @Test fun localProviderCapturesOnlyQuestionAndOneContinuation() = runBlocking {
        val requests = mutableListOf<Pair<List<UIMessage>, TextGenerationParams>>()
        val arguments = """{"questions":[{"id":"direction","question":"Where?","options":["west","east"],"selection_type":"single"}]}"""
        val provider = object : Provider<ProviderSetting> {
            override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = listOf(model)
            override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): TextGenerationResult {
                requests += messages to params
                val message = if (requests.size == 1) {
                    UIMessage.assistant("").copy(parts = listOf(UIMessagePart.Tool("ask-1", "ask_user", arguments)))
                } else UIMessage.assistant("Travel west.")
                return TextGenerationResult(id = "result", model = model.modelId, message = message, finishReason = "stop")
            }
            override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): Flow<StreamChunk> = emptyFlow()
        }
        val hooks = object : AgentHooks {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                StepRequest(messages, TextGenerationParams(model = model))
        }
        suspend fun generate(history: List<UIMessage>): AgentEvent.Finished =
            runAgent(AgentRequest(provider = provider, providerSetting = ProviderSetting.OpenAI(),
                messages = history, tools = storyQuestionTools(conversation, model), stream = false,
                retry = RetryPolicy.NONE), hooks).toList().filterIsInstance<AgentEvent.Finished>().single()
        val user = UIMessage.user("Choose our direction")
        val waiting = generate(listOf(user))
        assertEquals(AgentFinishReason.AwaitingApproval(setOf("ask-1")), waiting.reason)
        assertEquals(1, requests.size)
        assertEquals(listOf("ask_user"), requests.single().second.tools.map { it.name })
        val current = conversation.updateCurrentMessages(listOf(user, waiting.message))
        val answer = """{"answers":{"direction":"west"}}"""
        val approved = checkNotNull(current.withToolApproval("ask-1", ToolApprovalState.Answered(answer)))
        assertNull(approved.withToolApproval("ask-1", ToolApprovalState.Answered(answer)))
        assertNull(current.withToolApproval("old", ToolApprovalState.Answered(answer)))
        val finished = generate(approved.currentMessages)
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(waiting.message.id, finished.message.id)
        assertEquals(2, requests.size)
        assertEquals(listOf("ask_user"), requests.last().second.tools.map { it.name })
        val returned = requests.last().first.last().parts.filterIsInstance<UIMessagePart.Tool>().single()
        assertEquals(answer, returned.output.filterIsInstance<UIMessagePart.Text>().single().text)
        assertTrue(returned.isExecuted)
    }
}
