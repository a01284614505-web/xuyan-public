package me.rerere.rikkahub.service

import java.io.File
import java.net.URI
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.ImageGenSize
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class ChatImageGenerationTest {
    @get:Rule val folder = TemporaryFolder()
    private val model = Model(modelId = "../vendor/model", type = ModelType.IMAGE)
    private val provider = ProviderSetting.OpenAI(models = listOf(model))
    private val target = ImageTarget(model, provider)
    private val item = ImageGenerationItem(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
        "image/png",
    )
    private val auto = ImageGenSize.AUTO
    private var disk: Conversation? = null

    private suspend fun TestScope.session(chat: Conversation): ConversationSession {
        val store = object : ConversationStore {
            override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }
            override suspend fun write(previous: Conversation?, current: Conversation) { disk = current }
        }
        return ConversationSession(chat.id, chat, this, store, {}).also {
            it.initialize(load = { disk }, create = { chat })
        }
    }

    @Test fun settingsAndExplicitPrompt() {
        val settings = Settings(providers = listOf(provider), imageGenerationModelId = model.id)
        assertEquals(target, settings.chatImageTarget())
        assertNull(settings.copy(imageGenerationModelId = Uuid.random()).chatImageTarget())
        assertNull(settings.copy(providers = listOf(provider.copy(enabled = false))).chatImageTarget())
        assertNull(settings.copy(providers = listOf(provider.copy(models = listOf(model.copy(type = ModelType.CHAT))))).chatImageTarget())
        // Model names are not capabilities: aliases on compatible relays may expose size.
        val grokAlias = model.copy(modelId = "grok-image")
        fun supportsSize(candidate: Model, baseUrl: String): Boolean {
            val configured = provider.copy(baseUrl = baseUrl, models = listOf(candidate))
            return checkNotNull(settings.copy(providers = listOf(configured)).chatImageTarget()).supportsSize
        }
        assertTrue(supportsSize(grokAlias, provider.baseUrl))
        assertTrue(supportsSize(grokAlias, "https://relay.example/v1"))
        // Preserve direct xAI's default, while honoring explicit per-model capability declarations.
        assertFalse(supportsSize(grokAlias, "https://api.x.ai/v1"))
        assertFalse(supportsSize(grokAlias.copy(imageSizeSupported = false), "https://relay.example/v1"))
        assertTrue(supportsSize(grokAlias.copy(imageSizeSupported = true), "https://api.x.ai/v1"))
        assertEquals(auto, ImagePreset().size)
        assertEquals("selected", ImagePreset().prompt(" selected "))
        assertEquals("selected\nscene\nink\nsunset", ImagePreset("ink", "sunset").prompt("selected", scene = "scene"))
    }

    @Test fun singleRequestAndPersistentImageOnEmptyDraft() = runTest {
        val chat = Conversation.ofId(Uuid.random())
        val session = session(chat)
        var calls = 0
        session.generateChatImage(chat, target, "preview", auto, { true }, { params ->
            calls++
            assertEquals(model, params.model)
            assertEquals("preview", params.prompt)
            assertEquals(1, params.numOfImages)
            assertTrue(params.customBody.isEmpty())
            flowOf(item.copy(partial = true, data = "!"), item, item)
        }, { bytes ->
            val name = me.rerere.rikkahub.data.files.FileUtils.buildUuidFileName("generated.png", null)
            val file = folder.newFile(name)
            file.writeBytes(bytes)
            StoredChatImage(file.toURI().toString()) { file.delete() }
        })
        assertEquals(1, calls)
        val saved = checkNotNull(disk).currentMessages.single()
        assertEquals(model.id, saved.modelId)
        val file = File(URI((saved.parts.single() as UIMessagePart.Image).url))
        assertEquals(folder.root.canonicalFile, file.canonicalFile.parentFile)
        assertArrayEquals(java.util.Base64.getDecoder().decode(item.data), file.readBytes())
    }

    @Test fun branchSwitchDuringSaveDiscardsFile() = runTest {
        val node = MessageNode(messages = listOf(UIMessage.assistant("a"), UIMessage.assistant("b")))
        val chat = Conversation.ofId(Uuid.random(), messages = listOf(node))
        val session = session(chat)
        val file = folder.newFile()
        val failure = runCatching {
            session.generateChatImage(chat, target, "preview", auto, { true }, { flowOf(item) }, {
                session.update { it.copy(messageNodes = listOf(node.copy(selectIndex = 1))) }
                StoredChatImage(file.toURI().toString()) { file.delete() }
            })
        }.exceptionOrNull()
        assertTrue(failure is ImageChatChanged)
        assertFalse(file.exists())
        assertNull(disk)
        assertEquals(1, session.state.value.messageNodes.single().selectIndex)
    }

    @Test fun cancellationAndDuplicateNeverWriteOrRetry() = runTest {
        val chat = Conversation.ofId(Uuid.random())
        val session = session(chat)
        val started = CompletableDeferred<Unit>()
        var calls = 0
        suspend fun generate() = session.generateChatImage(chat, target, "preview", auto, { true }, {
            calls++
            flow {
                started.complete(Unit)
                awaitCancellation()
            }
        }, { error("unexpected storage") })
        val job = launch { generate() }
        started.await()
        assertTrue(runCatching { generate() }.exceptionOrNull() is ImageChatChanged)
        job.cancelAndJoin()
        assertEquals(1, calls)
        assertNull(disk)
        assertFalse(session.imageMutex.isLocked)
    }

    @Test fun staleModelOrBlankPromptCannotStartRequest() = runTest {
        val chat = Conversation.ofId(Uuid.random())
        val session = session(chat)
        suspend fun generate(prompt: String) = session.generateChatImage(
            chat, target, prompt, auto, { false },
            { error("unexpected request") }, { error("unexpected storage") },
        )
        assertTrue(runCatching { generate(" ") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { generate("preview") }.exceptionOrNull() is ImageChatChanged)
        assertNull(disk)
    }

    @Test fun invalidResponseNeverSaved() = runTest {
        val chat = Conversation.ofId(Uuid.random())
        val session = session(chat)
        val failure = runCatching {
            session.generateChatImage(chat, target, "preview", auto, { true }, {
                flowOf(item.copy(data = "!!"))
            }, { error("unexpected storage") })
        }.exceptionOrNull()
        assertTrue(failure is InvalidImageResult)
        assertNull(disk)
    }
}
