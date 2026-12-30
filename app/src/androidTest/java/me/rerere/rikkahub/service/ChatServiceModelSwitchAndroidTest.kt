package me.rerere.rikkahub.service

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.ConversationRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/** Production ChatService + real Room; only a disposable debug emulator may run this test. */
@RunWith(AndroidJUnit4::class)
class ChatServiceModelSwitchAndroidTest {
    @Test
    fun emptyDraftThenDurableModelChangesStayInTheirOwnConversation() = runBlocking {
        check(BuildConfig.DEBUG && (
            Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
                Build.MODEL.contains("sdk", ignoreCase = true)
            )) { "Run only on a disposable debug Android emulator" }

        val koin = GlobalContext.get()
        val settingsStore = koin.get<SettingsStore>()
        val service = koin.get<ChatService>()
        val repository = koin.get<ConversationRepository>()
        val original = settingsStore.awaitLoaded()
        val modelA = Model(modelId = "qa-mock-a", displayName = "QA mock A")
        val modelB = Model(modelId = "qa-mock-b", displayName = "QA mock B")
        val provider = ProviderSetting.OpenAI(
            name = "Disposable QA", models = listOf(modelA, modelB), baseUrl = "http://127.0.0.1:1/v1",
        )
        val assistant = Assistant(chatModelId = modelA.id)
        val first = Uuid.random()
        val second = Uuid.random()

        try {
            settingsStore.update { current ->
                current.copy(
                    providers = current.providers + provider,
                    assistants = current.assistants + assistant,
                    assistantId = assistant.id,
                    chatModelId = modelA.id,
                )
            }
            service.addConversationReference(first)
            service.addConversationReference(second)
            service.initializeConversation(first)
            assertNull(repository.getConversationById(first))
            service.updateChatAssistant(first) { it.copy(chatModelId = modelB.id) }
            assertTrue(checkNotNull(service.getConversation(first)).newConversation)
            assertEquals(modelB.id, service.getConversation(first)?.config?.chatModelId)
            assertNull(repository.getConversationById(first))

            // Explicit title creates the initial durable aggregate without a paid model call.
            service.updateTitle(first, "Synthetic persisted draft", checkNotNull(service.getConversation(first)))
            assertEquals(modelB.id, repository.getConversationById(first)?.config?.chatModelId)
            assertEquals("Synthetic persisted draft", repository.getConversationById(first)?.title)
            service.initializeConversation(second)
            assertEquals(modelA.id, service.getConversation(second)?.config?.chatModelId)

            service.updateChatAssistant(first) { it.copy(chatModelId = modelA.id) }
            assertEquals(modelA.id, repository.getConversationById(first)?.config?.chatModelId)
            service.updateChatAssistant(second) { it.copy(chatModelId = modelB.id) }
            assertEquals(modelB.id, service.getConversation(second)?.config?.chatModelId)
            assertNull(repository.getConversationById(second))
            assertEquals(modelA.id, repository.getConversationById(first)?.config?.chatModelId)
            assertEquals(modelA.id, settingsStore.awaitLoaded().assistants.first { it.id == assistant.id }.chatModelId)
        } finally {
            service.deleteConversation(first)
            service.deleteConversation(second)
            service.removeConversationReference(first)
            service.removeConversationReference(second)
            settingsStore.update { current -> current.copy(
                providers = current.providers.filterNot { it.id == provider.id },
                assistants = current.assistants.filterNot { it.id == assistant.id },
                assistantId = original.assistantId,
                chatModelId = original.chatModelId,
            ) }
        }
    }
}
