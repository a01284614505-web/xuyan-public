package me.rerere.rikkahub.data.model

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.datastore.Settings
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class MessageDeliveryOptionsTest {
    @Test
    fun oldAssistantSettingsAndLegacyGlobalFlagDoNotEnableNewMode() {
        val settings = Json { ignoreUnknownKeys = true }
        val assistant = settings.decodeFromString<Assistant>("{}")
        assertEquals(MessageDeliveryOptions(), assistant.messageDelivery)
        assertFalse(assistant.messageDelivery.enabled(false))
        assertFalse(assistant.messageDelivery.enabled(true))
        assertFalse(assistant.messageDelivery.realtimeEnabled(false))
        val legacy = settings.decodeFromString<me.rerere.rikkahub.service.companion.CompanionOptions>(
            """{"bubbles":true,"count":5,"low":100,"high":999}"""
        )
        assertTrue(legacy.bubbles) // solely a migration hint; no current runtime uses it
    }

    @Test
    fun assistantIsolationIsLiveAcrossPinnedConversationsAndModelSwitch() {
        val a = Assistant(messageDelivery = MessageDeliveryOptions(continuous = true, realtime = true))
        val b = Assistant()
        val settings = Settings(assistantId = a.id, assistants = listOf(a, b))
        val first = Conversation.ofId(Uuid.random(), assistantId = a.id).copy(config = ConversationConfig())
        val second = Conversation.ofId(Uuid.random(), assistantId = b.id).copy(config = ConversationConfig())
        assertTrue(settings.getAssistantOf(first).messageDelivery.enabled(false))
        assertFalse(settings.getAssistantOf(first).messageDelivery.enabled(true))
        assertFalse(settings.getAssistantOf(second).messageDelivery.enabled(false))
        assertFalse(settings.getAssistantOf(second).messageDelivery.realtimeEnabled(false))
        val switched = first.copy(config = ConversationConfig(chatModelId = Uuid.random()))
        assertEquals(a.messageDelivery, settings.getAssistantOf(switched).messageDelivery)
        val deleted = settings.copy(assistants = listOf(a))
        assertFalse(deleted.getAssistantOf(second).messageDelivery.realtimeEnabled(false))
        val changed = settings.copy(assistants = listOf(a.copy(messageDelivery = MessageDeliveryOptions()), b))
        assertFalse(changed.getAssistantOf(first).messageDelivery.enabled(false))
    }

    @Test
    fun unrelatedChatSettingEditCannotResurrectStaleDeliverySettings() {
        val stored = Assistant()
        val stale = stored.copy(messageDelivery = MessageDeliveryOptions(continuous = true, rpContinuous = true))
        val newConversation = Conversation.ofId(Uuid.random(), assistantId = stored.id)
        assertEquals(stored.messageDelivery, stale.withoutConversationFields(newConversation, stored).messageDelivery)
        assertEquals(stored.messageDelivery, stale.withoutConversationFields(newConversation.copy(config = ConversationConfig()), stored).messageDelivery)
    }

    @Test
    fun explicitRpSettingAndMalformedImportAreBounded() {
        val mode = MessageDeliveryOptions(continuous = true, realtime = true, rpContinuous = true)
        assertTrue(mode.enabled(true))
        assertTrue(mode.realtimeEnabled(true))
        val stored = Json.decodeFromString<Assistant>(Json.encodeToString(Assistant(messageDelivery = mode)))
        assertEquals(mode, stored.messageDelivery)
        val corrupted = mode.copy(count = Int.MAX_VALUE, low = Int.MAX_VALUE, high = Int.MIN_VALUE)
        assertEquals(5, corrupted.maxBubbles)
        assertEquals(5000L, corrupted.delayMs())
    }

    @Test fun oneRealtimePreferenceDoesNotOverrideRpPermissionOrUnsupportedPersistentModel() {
        val off = MessageDeliveryOptions()
        assertFalse(off.realtimeEnabled(false))
        val enabled = off.copy(realtime = true)
        assertTrue(enabled.realtimeEnabled(false))
        assertFalse(enabled.realtimeEnabled(true))
        assertFalse(enabled.realtimeAvailable(true))
        assertFalse(enabled.realtimeEnabled(false, persistentReasoning = true))
        assertFalse(enabled.copy(continuous = true).enabled(false, persistentReasoning = true))
        assertTrue(enabled.copy(rpContinuous = true).realtimeEnabled(true))
        assertFalse(enabled.copy(rpContinuous = true).realtimeEnabled(true, persistentReasoning = true))
        // Unsupported model uses normal queue without erasing preference for a later model.
        assertTrue(enabled.realtime)
        assertTrue(enabled.realtimeEnabled(false, persistentReasoning = false))
    }

}
