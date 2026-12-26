package me.rerere.ai.provider

import android.content.Context
import me.rerere.ai.provider.providers.chatgpt.ChatGPTProvider
import me.rerere.ai.provider.providers.claude.ClaudeProvider
import me.rerere.ai.provider.providers.google.GoogleProvider
import me.rerere.ai.provider.providers.grok.GrokProvider
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import me.rerere.ai.util.ImageEncodeCache
import okhttp3.OkHttpClient

/**
 * Provider管理器，负责注册和获取Provider实例
 */
class ProviderManager(
    client: OkHttpClient,
    context: Context,
    accountCredentials: AccountCredentialProvider,
    private val requestBudget: () -> RequestBudget = { RequestBudget() },
    private val budgetDecision: (suspend (RequestBudgetPrompt) -> RequestBudgetDecision)? = null,
    private val budgetObservation: ((BudgetObservation) -> Unit)? = null,
) {
    // 存储已注册的Provider实例
    private val providers = mutableMapOf<String, Provider<*>>()

    init {
        ImageEncodeCache.init(context.cacheDir)

        // 注册默认Provider
        registerProvider("openai", OpenAIProvider(client, context))
        registerProvider("google", GoogleProvider(client, context))
        registerProvider("claude", ClaudeProvider(client, context))
        registerProvider("chatgpt", ChatGPTProvider(client, accountCredentials))
        registerProvider("grok", GrokProvider(client, accountCredentials))
    }

    /**
     * 注册Provider实例
     *
     * @param name Provider名称
     * @param provider Provider实例
     */
    fun <T : ProviderSetting> registerProvider(name: String, provider: Provider<T>) {
        providers[name] = provider
    }

    /**
     * 获取Provider实例
     *
     * @param name Provider名称
     * @return Provider实例，如果不存在则返回null
     */
    fun getProvider(name: String): Provider<*> {
        return BudgetGuardProvider(rawProvider(name), budget = requestBudget)
    }

    @Suppress("UNCHECKED_CAST")
    private fun rawProvider(name: String): Provider<ProviderSetting> =
        (providers[name] ?: throw IllegalArgumentException("Provider not found: $name")) as Provider<ProviderSetting>

    /**
     * 根据ProviderSetting获取对应的Provider实例
     *
     * @param setting Provider设置
     * @return Provider实例，如果不存在则返回null
     */
    fun <T : ProviderSetting> getProviderByType(setting: T, interactiveBudget: Boolean = false): Provider<T> {
        @Suppress("UNCHECKED_CAST")
        val raw = when (setting) {
            is ProviderSetting.OpenAI -> rawProvider("openai")
            is ProviderSetting.Google -> rawProvider("google")
            is ProviderSetting.Claude -> rawProvider("claude")
            is ProviderSetting.ChatGPT -> rawProvider("chatgpt")
            is ProviderSetting.Grok -> rawProvider("grok")
        } as Provider<T>
        return BudgetGuardProvider(raw, if (interactiveBudget) budgetDecision else null,
            if (interactiveBudget) budgetObservation else null, requestBudget)
    }
}
