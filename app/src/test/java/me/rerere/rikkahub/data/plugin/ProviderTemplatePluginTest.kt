package me.rerere.rikkahub.data.plugin

import me.rerere.ai.provider.*
import org.junit.Assert.*
import org.junit.Test

class ProviderTemplatePluginTest {
    @Test fun importCreatesDisabledCredentialFreeModelsAndParameters() {
        val imported = ProviderTemplatePlugin.parse(ProviderTemplatePlugin.EXAMPLE)
        val provider = imported.provider
        assertFalse(provider.enabled)
        assertEquals("", provider.apiKey)
        assertTrue(provider.customHeaders.isEmpty())
        assertEquals(listOf(ModelType.CHAT, ModelType.IMAGE), provider.models.map { it.type })
        assertTrue(provider.models[1].imageSizeSupported == true)
        assertEquals("quality", provider.models[1].customBodies.single().key)
        assertEquals("https://example.com/v1/images/generations", provider.imageEndpoint().toString())
        val existing = ProviderSetting.OpenAI(name = "Old", apiKey = "synthetic-local-key")
        val updated = imported.appendTo(listOf(existing))
        assertSame(existing, updated.first())
        assertTrue(runCatching { imported.appendTo(updated) }.isFailure)
        assertEquals("synthetic-local-key", (updated.first() as ProviderSetting.OpenAI).apiKey)
    }

    @Test fun wrongResourceOrCredentialAndCodeFieldsCannotBecomeProvider() {
        val source = ProviderTemplatePlugin.EXAMPLE
        val bad = listOf(
            source.replace("\"schema\": 1", "\"schema\": 1, \"script\": \"execute\""),
            source.replace("\"name\": \"My relay\"", "\"name\": \"My relay\", \"api_key\": \"secret\""),
            source.replace("\"quality\":\"standard\"", "\"quality\":\"{{apiKey}}\""),
            source.replace("\"quality\":\"standard\"", "\"prompt\":\"replace\""),
            source.replace("https://example.com/v1", "https://user:password@example.com/v1"),
            source.replace("/images/generations", "//other.example/images/generations"),
            """{"spec":"chara_card_v2","data":{"name":"Wrong slot"}}"""
        )
        bad.forEach { assertTrue(runCatching { ProviderTemplatePlugin.parse(it) }.isFailure) }
    }

    @Test fun relayReferenceCapabilityAndModelParametersAreIndependent() {
        val source = ProviderTemplatePlugin.EXAMPLE.replace(
            "\"image_size\":true", "\"image_size\":false,\"image_edit_via_generations\":true")
        val imported = ProviderTemplatePlugin.parse(source).provider
        val image = imported.models.last()
        assertFalse(imported.supportsImageSize(image))
        assertTrue(imported.editsViaImageGenerations(image))
        assertEquals("https://example.com/v1/images/edits", imported.imageEndpoint(true).toString())
    }
}
