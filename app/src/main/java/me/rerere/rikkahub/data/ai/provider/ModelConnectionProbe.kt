package me.rerere.rikkahub.data.ai.provider

import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.RequestLoggingInterceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.util.concurrent.TimeUnit

internal suspend fun <S : ProviderSetting> Provider<S>.probeText(
    providerSetting: S,
    model: Model,
): String = generateText(
    providerSetting = providerSetting,
    messages = listOf(UIMessage.user("Reply with OK.")),
    params = TextGenerationParams(
        model = model.copy(tools = emptySet()),
        customHeaders = model.customHeaders,
        customBody = model.customBodies,
        reasoningLevel = ReasoningLevel.AUTO,
        sessionId = null,
    ),
).message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

internal fun createModelConnectionProbe(client: OkHttpClient): suspend (ProviderSetting.OpenAI, Model) -> Boolean {
    val probeClient = client.newBuilder()
        .apply {
            interceptors().removeAll { it is HttpLoggingInterceptor }
            networkInterceptors().removeAll { it is RequestLoggingInterceptor }
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    val provider = OpenAIProvider(client = probeClient, logPayloads = false)
    return { setting, model -> provider.probeText(setting, model).isNotBlank() }
}
