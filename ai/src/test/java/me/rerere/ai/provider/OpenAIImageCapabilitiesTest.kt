package me.rerere.ai.provider

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class OpenAIImageCapabilitiesTest {
    private val relay = ProviderSetting.OpenAI(baseUrl = "https://relay.example/v1/")
    private val model = Model(modelId = "relay-grok-image", type = ModelType.IMAGE)
    private fun params(size: String = "1024x1024", model: Model = this.model, body: List<CustomBody> = emptyList()) =
        ImageGenerationParams(model, "Draw an original mountain", size = size, customBody = body)

    @Test fun arbitraryRelayUsesSameEndpointAndParametersWithoutNameGuessing() {
        assertEquals("https://relay.example/v1/images/generations", relay.imageEndpoint().toString())
        val request = relay.imageGenerationBody(params(body = listOf(CustomBody("quality", JsonPrimitive("high")))))
        assertEquals(JsonPrimitive("relay-grok-image"), request["model"])
        assertEquals(JsonPrimitive("1024x1024"), request["size"])
        assertEquals(JsonPrimitive("high"), request["quality"])
        assertEquals(JsonPrimitive(1), request["n"])
    }

    @Test fun explicitCapabilityAndAutoSizeDoNotInventUnsupportedSize() {
        assertFalse(relay.imageGenerationBody(params(model = model.copy(imageSizeSupported = false))).containsKey("size"))
        assertFalse(relay.imageGenerationBody(params(size = "auto")).containsKey("size"))
        assertEquals(JsonPrimitive("custom"),
            relay.imageGenerationBody(params(size = "auto", body = listOf(CustomBody("size", JsonPrimitive("custom")))))["size"])
        assertEquals(JsonPrimitive("1024x1024"),
            relay.imageGenerationBody(params(body = listOf(CustomBody("size", JsonPrimitive("custom")))))["size"])
        assertFalse(ProviderSetting.OpenAI(baseUrl = "https://api.x.ai/v1").supportsImageSize(model))
    }

    @Test fun templateCanConfigureRelativeImagePathsAndReferenceTransport() {
        val configured = relay.copy(imageGenerationsPath = "/media/generations", imageEditsPath = "/media/edits")
        assertEquals("https://relay.example/v1/media/generations", configured.imageEndpoint().toString())
        assertEquals("https://relay.example/v1/media/edits", configured.imageEndpoint(true).toString())
        assertTrue(configured.editsViaImageGenerations(model.copy(imageEditViaGenerations = true)))
        assertFalse(configured.editsViaImageGenerations(model))
        listOf("https://other.example/path", "//other.example/path", "/../secret", "/x?token=bad").forEach {
            assertTrue(runCatching { relay.copy(imageGenerationsPath = it).imageEndpoint() }.isFailure)
        }
    }

    @Test fun reviewedCoreRequestCannotBeOverriddenByCustomParameters() {
        for (key in listOf("model", "prompt", "n", "N")) {
            assertTrue(runCatching { relay.imageGenerationBody(params(body = listOf(CustomBody(key, JsonPrimitive("other"))))) }.isFailure)
        }
        assertTrue(runCatching { relay.imageGenerationBody(params().copy(numOfImages = 100)) }.isFailure)
    }
    @Test fun returnedImageUrlsAllowRelativeAndSignedHttpsButNotCredentialsOrCleartextDowngrade() {
        val origin = relay.imageEndpoint()
        assertEquals("https://relay.example/v1/media/picture.png", imageResponseUrl("/v1/media/picture.png", origin).toString())
        assertEquals("https://cdn.example/p.png?sig=xyz", imageResponseUrl("https://cdn.example/p.png?sig=xyz", origin).toString())
        for (url in listOf("http://cdn.example/p.png", "https://user:secret@cdn.example/p.png", "file:///tmp/image")) {
            assertTrue(runCatching { imageResponseUrl(url, origin) }.isFailure)
        }
    }
}
