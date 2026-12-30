package me.rerere.rikkahub.data.datastore

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class OfficialProviderCatalogTest {
    private val hubId = Uuid.parse("1b1395ed-b702-4aeb-8bc1-b681c4456953")
    private val martId = Uuid.parse("2a05506f-3a59-450a-a493-33a82bc85a81")
    private val naId = Uuid.parse("228e2443-f3bb-4222-970c-2c800aff514d")
    private fun stock() = ProviderSetting.OpenAI(id = hubId, name = "AiHubMix", baseUrl = "https://aihubmix.com/v1",
        apiKey = "", builtIn = true)
    private fun mart() = ProviderSetting.OpenAI(id = martId, name = "APIMart", baseUrl = "https://api.apimart.ai/v1",
        apiKey = "", builtIn = true)

    @Test fun `clean installation contains only official vendor templates without promoted catalog`() {
        assertEquals(12, DEFAULT_PROVIDERS.size)
        assertTrue(DEFAULT_PROVIDERS.none { it.id in retiredProviderCatalogIds })
        assertTrue(RECOMMENDED_PROVIDERS.isEmpty())
        assertEquals(DEFAULT_PROVIDERS.map { it.id }, Settings(providers = emptyList()).normalized().providers.map { it.id })
        assertTrue(DEFAULT_PROVIDERS.any { it.id == DEEPSEEK_PROVIDER_ID })
        assertEquals("https://api.anthropic.com/v1", ProviderSetting.Claude().baseUrl)
    }

    @Test fun `exact legacy stock survives unknown usage but is removed with complete unused evidence`() {
        // Serializer drops transient builtIn/marketing metadata on restore.
        val decoded = Json.decodeFromString<ProviderSetting>(Json.encodeToString<ProviderSetting>(stock()))
        assertFalse(decoded.builtIn)
        val original = Settings(providers = listOf(decoded, mart()))
        val deferred = original.normalized()
        assertTrue(deferred.hasUnreviewedRetiredStock())
        assertFalse(deferred.providers.single { it.id == hubId }.builtIn)
        val cleaned = deferred.withRetiredProviderCatalog(emptySet()).normalized()
        assertTrue(cleaned.providers.none { it.id == hubId || it.id == martId })
        assertFalse(cleaned.hasUnreviewedRetiredStock())
        assertEquals(cleaned.providers.map { it.id }, cleaned.normalized().providers.map { it.id })
    }

    @Test fun `configured legacy and custom relay fields and exact selected model identity survive`() {
        val model = Model(modelId = "fixture-model",
            customHeaders = listOf(CustomHeader("X-Model", "synthetic")))
        val configured = stock().copy(name = "User's gateway", apiKey = "synthetic-key", models = listOf(model),
            baseUrl = "https://relay.example.invalid/v1", customHeaders = listOf(CustomHeader("X-Header", "synthetic")),
            useResponseApi = true)
        val custom = ProviderSetting.OpenAI(name = "Custom", apiKey = "synthetic-other", baseUrl = "https://custom.example.invalid/v1")
        val settings = Settings(providers = listOf(configured, custom), chatModelId = model.id,
            favoriteModels = listOf(model.id), assistants = listOf(Assistant(chatModelId = model.id)))
        val migrated = settings.withRetiredProviderCatalog(emptySet()).normalized()
        val kept = migrated.providers.single { it.id == hubId } as ProviderSetting.OpenAI
        assertEquals(configured.id, kept.id)
        assertEquals(configured.apiKey, kept.apiKey)
        assertEquals(configured.baseUrl, kept.baseUrl)
        assertEquals(configured.customHeaders, kept.customHeaders)
        assertEquals(configured.models, kept.models)
        assertEquals(configured.useResponseApi, kept.useResponseApi)
        assertEquals(model.id, migrated.chatModelId)
        assertEquals(listOf(model.id), migrated.favoriteModels)
        assertEquals(custom, migrated.providers.single { it.id == custom.id })
        assertFalse(kept.builtIn)
        assertTrue(hubId in migrated.retainedLegacyProviderIds)
        assertTrue(migrated.copy(providers = migrated.providers.filterNot { it.id == hubId }).normalized().providers.none { it.id == hubId })
    }

    @Test fun `edited disabled quota or protocol settings are not classified as untouched`() {
        val changed = stock().copy(enabled = false)
        val protocol = mart().copy(chatCompletionsPath = "/different")
        val result = Settings(providers = listOf(changed, protocol)).withRetiredProviderCatalog(emptySet()).normalized()
        assertFalse(result.providers.single { it.id == hubId }.enabled)
        assertEquals("/different", (result.providers.single { it.id == martId } as ProviderSetting.OpenAI).chatCompletionsPath)
        assertTrue(result.retainedLegacyProviderIds.containsAll(listOf(hubId, martId)))
    }

    @Test fun `usage and nested override preserve stock plus explicitly added recommendation only entries`() {
        val other = ProviderSetting.OpenAI(models = listOf(Model(modelId = "fixture", providerOverwrite = mart())))
        val recommendation = ProviderSetting.OpenAI(id = naId, name = "钠API", baseUrl = "https://naapi.cc/v1")
        val settings = Settings(providers = listOf(stock(), mart(), other, recommendation))
        val migrated = settings.withRetiredProviderCatalog(setOf(hubId)).normalized()
        for (id in listOf(hubId, martId, naId)) {
            assertFalse(migrated.providers.single { it.id == id }.builtIn)
            assertTrue(id in migrated.retainedLegacyProviderIds)
        }
    }

    @Test fun `retained marker survives preferences and a later reset or restore`() {
        val saved = Settings(providers = listOf(stock().copy(apiKey = "synthetic"))).normalized()
        val restored = mutablePreferencesOf().apply { putSettings(saved) }.toSettings()
        assertTrue(hubId in restored.retainedLegacyProviderIds)
        val reset = restored.copy(providers = listOf(stock())).withRetiredProviderCatalog(emptySet()).normalized()
        assertTrue(reset.providers.any { it.id == hubId })
    }

    @Test fun `stock duplicate cannot replace edited provider with the same historical identity`() {
        val configured = stock().copy(apiKey = "synthetic-duplicate")
        val value = Settings(providers = listOf(stock(), configured)).normalized()
        assertEquals("synthetic-duplicate", (value.providers.single { it.id == hubId } as ProviderSetting.OpenAI).apiKey)
    }
}
